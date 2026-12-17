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

import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CopyOnWriteArrayList

import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import groovyx.gpars.dataflow.operator.DataflowProcessor
import nextflow.Session
import nextflow.cache.CacheDB
import nextflow.util.LoggerHelper

/**
 * Session for the REPL, which runs each snippet as a separate
 * dataflow network. Errors and interrupts cancel the current snippet
 * instead of terminating the session.
 */
@Slf4j
@CompileStatic
class ReplSession extends Session {

    private volatile Throwable snippetError

    private volatile boolean interrupted

    private final List<Runnable> sourceCancellers = new CopyOnWriteArrayList<>()

    ReplSession(Map config) {
        super(config)
    }

    Throwable getSnippetError() { snippetError }

    boolean isInterrupted() { interrupted }

    // the REPL does not run tasks, so it does not need a cache
    @Override
    protected CacheDB createCache() {
        return null
    }

    /**
     * Register an action that stops a channel source (e.g. a timer)
     * when the current snippet is cancelled.
     *
     * @param action
     */
    void addSourceCanceller(Runnable action) {
        sourceCancellers.add(action)
    }

    /**
     * Fail the current snippet.
     *
     * @param cause
     */
    @Override
    void abort(Throwable cause) {
        if( snippetError == null && !interrupted ) {
            snippetError = cause ?: new IllegalStateException('Snippet aborted')
            System.err.println(formatError(snippetError))
        }
        terminateSnippet()
    }

    static String formatError(Throwable e) {
        while( e instanceof InvocationTargetException && e.cause != null )
            e = e.cause
        final message = e instanceof MissingMethodException
            ? LoggerHelper.getMissingMethodMessage((MissingMethodException) e)
            : e.message
        final line = snippetLine(e)
        final location = line > 0 ? " (snippet line $line)" : ''
        return "ERROR ~ ${message ?: "Unexpected error [${e.class.simpleName}]"}${location}"
    }

    /**
     * Find the snippet line at which an error was raised, if any.
     *
     * @param e
     */
    static int snippetLine(Throwable e) {
        for( final el : e.getStackTrace() ) {
            if( el.getFileName() == ReplCompiler.MAIN_CLASS_NAME && el.getLineNumber() > 0 )
                return el.getLineNumber()
        }
        return -1
    }

    /**
     * Cancel the current snippet, e.g. on Ctrl+C.
     */
    void cancel() {
        interrupted = true
        terminateSnippet()
    }

    /**
     * Start the dataflow network of the current snippet, i.e. run
     * the igniters registered while the snippet was evaluated.
     */
    void igniteSnippet() {
        final actions = new ArrayList<Closure>(igniters)
        igniters.clear()
        for( final action : actions ) {
            if( snippetError != null || interrupted )
                break
            try {
                action.call()
            }
            catch( Throwable e ) {
                abort(e)
            }
        }
    }

    /**
     * Wait for the operators of the current snippet to terminate.
     */
    void awaitSnippet() {
        while( !allOperators.isEmpty() ) {
            final itr = allOperators.iterator()
            while( itr.hasNext() ) {
                itr.next().join()
                itr.remove()
            }
        }
    }

    /**
     * Reset the snippet state once a snippet is completed.
     */
    void resetSnippet() {
        igniters.clear()
        allOperators.clear()
        sourceCancellers.clear()
        snippetError = null
        interrupted = false
    }

    /**
     * Stop the channel sources of the current snippet, e.g. timers
     * that keep running after downstream operators have stopped.
     */
    void stopSources() {
        for( final action : sourceCancellers ) {
            try {
                action.run()
            }
            catch( Throwable e ) {
                log.debug "Unable to stop channel source -- cause: ${e.message}"
            }
        }
        sourceCancellers.clear()
    }

    private void terminateSnippet() {
        stopSources()
        for( final DataflowProcessor op : allOperators )
            op.terminate()
    }

}
