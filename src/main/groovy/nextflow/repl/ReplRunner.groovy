/*
 * Copyright 2026, Ben Sherman
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package nextflow.repl

import java.util.concurrent.TimeUnit

import groovy.transform.CompileStatic
import groovy.transform.PackageScope
import groovy.util.logging.Slf4j
import groovyx.gpars.dataflow.DataflowReadChannel
import groovyx.gpars.dataflow.DataflowVariable
import groovyx.gpars.dataflow.operator.ControlMessage
import nextflow.dataflow.ChannelImpl
import nextflow.dataflow.ValueImpl
import nextflow.extension.CH
import nextflow.extension.DataflowHelper
import nextflow.script.BaseScript
import nextflow.script.ChannelOut
import nextflow.script.DataflowTypeHelper
import nextflow.script.ScriptMeta
import nextflow.script.parser.v2.StandardErrorListener
import nextflow.script.types.Channel
import nextflow.script.types.Value
import org.codehaus.groovy.ast.ClassHelper
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.control.CompilationFailedException
import org.codehaus.groovy.control.SourceUnit
import org.codehaus.groovy.control.messages.SyntaxErrorMessage
import org.codehaus.groovy.control.messages.WarningMessage
import org.codehaus.groovy.syntax.Token
import org.codehaus.groovy.runtime.InvokerHelper
import org.codehaus.groovy.syntax.SyntaxException

/**
 * Evaluate code snippets eagerly, i.e. each snippet is compiled,
 * its dataflow network is executed to completion, and the result
 * is returned.
 *
 * Variables assigned by a snippet (without `def`) are visible to
 * subsequent snippets. The values of a channel are collected when
 * it is assigned, and replayed each time it is used.
 */
@Slf4j
@CompileStatic
class ReplRunner {

    enum Status { OK, INCOMPLETE, ERROR, INTERRUPTED }

    static class Result {
        final Status status
        final boolean hasValue
        final Object value

        Result(Status status, boolean hasValue=false, Object value=null) {
            this.status = status
            this.hasValue = hasValue
            this.value = value
        }
    }

    /**
     * The values of a channel from a previous snippet.
     */
    @PackageScope
    static class StoredChannel {
        final List values

        StoredChannel(List values) { this.values = values }

        ChannelImpl restore() {
            return new ChannelImpl(CH.emitAndClose(CH.create(), values))
        }
    }

    static private final long VALUE_TIMEOUT_SECS = 5

    private ReplSession session

    private boolean ansiLog

    private Map<String,Object> variables = new LinkedHashMap<>()

    private Map<String,ClassNode> variableTypes = new HashMap<>()

    private volatile Thread evalThread

    ReplRunner(ReplSession session, boolean ansiLog=false) {
        this.session = session
        this.ansiLog = ansiLog
    }

    ReplSession getSession() { session }

    Map<String,Object> getVariables() { variables }

    boolean isRunning() { evalThread != null }

    /**
     * Cancel the snippet being evaluated, if any.
     */
    void interrupt() {
        final thread = evalThread
        if( thread == null )
            return
        session.cancel()
        thread.interrupt()
    }

    /**
     * Evaluate a code snippet.
     *
     * @param source
     */
    Result eval(String source) {
        if( !source?.trim() )
            return new Result(Status.OK)

        final compiler = new ReplCompiler(ReplRunner.class.getClassLoader(), variableTypes())
        final Class main
        try {
            main = compiler.compile(source)
        }
        catch( CompilationFailedException e ) {
            if( ReplCompiler.isIncomplete(compiler.getErrors(), source) )
                return new Result(Status.INCOMPLETE)
            printErrors(compiler, e)
            return new Result(Status.ERROR)
        }
        printTypeErrors(compiler)
        return run(main, compiler.getAssignedTypes())
    }

    private Result run(Class main, Map<String,ClassNode> assignedTypes) {
        session.resetSnippet()
        CH.init()

        // make the variables of previous snippets visible to the snippet
        for( final entry : variables.entrySet() )
            session.binding.setVariable(entry.key, restore(entry.value))

        final script = (BaseScript) InvokerHelper.createScript(main, session.binding)
        ScriptMeta.get(script).setModule(false)
        session.binding.setSession(session)
        session.script = script

        final collected = new IdentityHashMap<Object,List>()
        Object result = null
        Map<String,Object> assigned = Map.of()
        evalThread = Thread.currentThread()
        try {
            // build the dataflow network
            result = script.run()
            assigned = new LinkedHashMap<String,Object>(script.getEntryFlow()?.getBinding()?.getVariables() ?: Map.of())

            // collect the values of each resulting channel
            collect(result, collected)
            for( final value : assigned.values() )
                collect(value, collected)

            // run the dataflow network to completion
            CH.broadcast()
            session.igniteSnippet()
            session.awaitSnippet()
            awaitValue(result)
            for( final value : assigned.values() )
                awaitValue(value)
        }
        catch( Throwable e ) {
            if( !session.isInterrupted() )
                session.abort(e)
            try {
                session.awaitSnippet()
            }
            catch( InterruptedException ignored ) {
                // the snippet is cancelled
            }
        }
        finally {
            evalThread = null
            Thread.interrupted()
            session.stopSources()
            CH.init()
        }

        if( session.isInterrupted() )
            return new Result(Status.INTERRUPTED)
        if( session.getSnippetError() != null )
            return new Result(Status.ERROR)

        for( final entry : assigned.entrySet() ) {
            variables.put(entry.key, store(entry.value, collected))
            final type = assignedTypes.get(entry.key)
            if( type != null && !ClassHelper.isDynamicTyped(type) )
                variableTypes.put(entry.key, type)
            else
                variableTypes.remove(entry.key)
        }

        return render(result, collected)
    }

    /**
     * Wait for a dataflow value that may be bound by a callback
     * (e.g. `toSortedList`) shortly after the operators terminate.
     *
     * @param value
     */
    private static void awaitValue(Object value) {
        value = DataflowTypeHelper.normalizeV1(value)
        if( value instanceof DataflowVariable && !value.isBound() )
            value.getVal(VALUE_TIMEOUT_SECS, TimeUnit.SECONDS)
    }

    /**
     * Get the type of each variable, using the type inferred by the
     * type checker if available, otherwise the runtime type.
     */
    private Map<String,ClassNode> variableTypes() {
        final result = new LinkedHashMap<String,ClassNode>()
        for( final entry : variables.entrySet() )
            result.put(entry.key, variableTypes.get(entry.key) ?: typeOf(entry.value))
        return result
    }

    private static ClassNode typeOf(Object value) {
        if( value instanceof StoredChannel )
            return ClassHelper.makeCached(Channel)
        if( value instanceof DataflowVariable )
            return ClassHelper.makeCached(Value)
        if( value == null || value instanceof Map )
            return ClassHelper.dynamicType()
        return ClassHelper.make(value.getClass())
    }

    private static void collect(Object value, Map<Object,List> collected) {
        value = DataflowTypeHelper.normalizeV1(value)
        if( value instanceof ChannelOut ) {
            for( final ch : (ChannelOut) value )
                collect(ch, collected)
        }
        else if( value instanceof Map ) {
            for( final el : ((Map) value).values() )
                collect(el, collected)
        }
        else if( CH.isChannelQueue(value) && !collected.containsKey(value) ) {
            final values = Collections.synchronizedList(new ArrayList())
            collected.put(value, values)
            final source = (DataflowReadChannel) CH.getReadChannel(value)
            DataflowHelper.subscribeImpl(source, [onNext: { it -> values.add(it) }] as Map<String,Closure>)
        }
    }

    /**
     * Convert a variable value into a form that can be restored
     * by subsequent snippets, i.e. replace each channel with
     * its collected values.
     *
     * @param value
     * @param collected
     */
    @PackageScope
    static Object store(Object value, Map<Object,List> collected) {
        value = DataflowTypeHelper.normalizeV1(value)
        if( value instanceof ChannelOut )
            value = channelOutToMap((ChannelOut) value)
        if( value instanceof Map && hasChannels((Map) value) )
            return ((Map) value).collectEntries { k, v -> [k, store(v, collected)] }
        if( CH.isChannelQueue(value) )
            return new StoredChannel(collected.get(value))
        return value
    }

    @PackageScope
    static Object restore(Object value) {
        if( value instanceof StoredChannel )
            return value.restore()
        if( value instanceof DataflowVariable )
            return new ValueImpl(value)
        if( value instanceof Map && hasChannels((Map) value) )
            return ((Map) value).collectEntries { k, v -> [k, restore(v)] }
        return value
    }

    private static boolean hasChannels(Map map) {
        return map.values().any { v ->
            v = DataflowTypeHelper.normalizeV1(v)
            v instanceof StoredChannel || CH.isChannel(v)
        }
    }

    private static Map channelOutToMap(ChannelOut channels) {
        final names = channels.getNames()
        if( names )
            return names.collectEntries { name -> [name, channels.getProperty(name)] }
        final result = new LinkedHashMap()
        channels.eachWithIndex { ch, i -> result.put(i, ch) }
        return result
    }

    private static Result render(Object value, Map<Object,List> collected) {
        value = DataflowTypeHelper.normalizeV1(value)
        if( value instanceof ChannelOut && ((ChannelOut) value).size() == 1 )
            value = ((ChannelOut) value)[0]
        if( value instanceof DataflowVariable ) {
            final dv = (DataflowVariable) value
            if( !dv.isBound() )
                return new Result(Status.OK)
            final inner = dv.getVal()
            return inner instanceof ControlMessage
                ? new Result(Status.OK)
                : new Result(Status.OK, true, inner)
        }
        return value != null
            ? new Result(Status.OK, true, renderValue(value, collected))
            : new Result(Status.OK)
    }

    private static Object renderValue(Object value, Map<Object,List> collected) {
        value = DataflowTypeHelper.normalizeV1(value)
        if( value instanceof ChannelOut )
            value = channelOutToMap((ChannelOut) value)
        if( value instanceof Map && hasChannels((Map) value) )
            return ((Map) value).collectEntries { k, v -> [k, renderValue(v, collected)] }
        if( value instanceof DataflowVariable ) {
            final dv = (DataflowVariable) value
            return dv.isBound() && !(dv.getVal() instanceof ControlMessage) ? dv.getVal() : null
        }
        if( CH.isChannelQueue(value) )
            return collected.get(value)
        return value
    }

    private void printErrors(ReplCompiler compiler, CompilationFailedException e) {
        final errors = compiler.getErrors()
        if( !errors ) {
            System.err.println(e.message)
            return
        }
        final listener = new StandardErrorListener('full', ansiLog, true)
        listener.beforeErrors()
        for( final message : errors ) {
            final SyntaxException cause = message.getCause()
            listener.onError(cause, 'snippet', compiler.getSource())
        }
        listener.afterErrors()
    }

    /**
     * Print type errors as warnings. As with `nextflow run`, type
     * errors do not fail the snippet.
     *
     * @param compiler
     */
    private void printTypeErrors(ReplCompiler compiler) {
        final errors = compiler.getTypeErrors()
        if( !errors )
            return
        final listener = new StandardErrorListener('full', ansiLog, true)
        listener.beforeErrors()
        for( final error : errors.sort(false) { e -> [e.getStartLine(), e.getStartColumn()] } ) {
            final source = compiler.getSource()
            listener.onWarning(asWarning(error, source), 'snippet', source)
        }
        listener.afterErrors()
    }

    /**
     * Convert a type error into a warning, padding the token text
     * to span the original error (same as `nextflow lint`).
     */
    private static WarningMessage asWarning(SyntaxException cause, SourceUnit source) {
        final width = cause.getEndLine() == cause.getStartLine()
            ? Math.max(cause.getEndColumn() - cause.getStartColumn(), 1)
            : 1
        final token = new Token(0, ' '.repeat(width), cause.getStartLine(), cause.getStartColumn())
        return new WarningMessage(WarningMessage.POSSIBLE_ERRORS, cause.getOriginalMessage(), token, source)
    }

}
