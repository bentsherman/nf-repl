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

import java.nio.file.Files
import java.nio.file.Paths

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.turbo.TurboFilter
import ch.qos.logback.core.spi.FilterReply
import groovy.transform.CompileStatic
import groovy.util.logging.Slf4j
import nextflow.Global
import nextflow.NF
import nextflow.SysEnv
import nextflow.exception.AbortOperationException
import org.codehaus.groovy.runtime.InvokerHelper
import org.slf4j.LoggerFactory
import org.slf4j.Marker
import sun.misc.Signal
import sun.misc.SignalHandler

/**
 * Evaluate code snippets interactively. Each snippet is executed
 * eagerly, including its dataflow logic.
 */
@Slf4j
@CompileStatic
class ReplCommand {

    private Map config

    private Map<String,String> params = new LinkedHashMap<>()

    ReplCommand(Map config, List<String> args) {
        this.config = config != null ? new LinkedHashMap(config) : new LinkedHashMap()
        parseArgs(args)
    }

    private void parseArgs(List<String> args) {
        int i = 0
        while( i < args.size() ) {
            final arg = args[i++]
            if( !arg.startsWith('--') || arg.length() == 2 )
                throw new AbortOperationException("Invalid argument '$arg' -- usage: nextflow plugin nf-repl:run [--<param> <value>]")
            final name = arg.substring(2)
            final eq = name.indexOf('=')
            if( eq > 0 )
                params.put(name.substring(0, eq), name.substring(eq + 1))
            else if( i < args.size() && !args[i].startsWith('--') )
                params.put(name, args[i++])
            else
                params.put(name, 'true')
        }
    }

    int run() {
        if( !NF.isSyntaxParserV2() )
            throw new AbortOperationException("The REPL requires the strict syntax parser (NXF_SYNTAX_PARSER=v2)")

        final baseDir = Paths.get('.').toAbsolutePath().normalize()

        // there is no params block, so apply command line params directly
        final allParams = new LinkedHashMap<String,Object>((Map<String,Object>) config.params ?: [:])
        allParams.putAll(params)
        config.put('params', allParams)

        // use a temporary work dir, since snippets do not run tasks
        final workDir = Files.createTempDirectory('nxf-repl')
        workDir.toFile().deleteOnExit()
        config.put('workDir', workDir.toString())

        // do not record the session in the history file
        final env = new HashMap<String,String>(SysEnv.get())
        env.put('NXF_IGNORE_RESUME_HISTORY', 'true')
        SysEnv.push(env)

        // errors are reported by the REPL session
        final errorFilter = new ErrorFilter()
        final loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory()
        errorFilter.start()
        loggerContext.addTurboFilter(errorFilter)

        final interactive = isTerminal()
        final session = new ReplSession(config)
        session.setBaseDir(baseDir)
        session.init(null, [], params, null)
        session.start()

        final runner = new ReplRunner(session, interactive && !System.getenv('NO_COLOR'))

        // exit on TERM and HUP (the session handlers would only cancel the current snippet)
        for( final name : ['TERM', 'HUP'] ) {
            Signal.handle(new Signal(name), { Signal sig ->
                runner.interrupt()
                System.exit(128 + sig.getNumber())
            } as SignalHandler)
        }
        try {
            if( interactive )
                new ReplConsole(runner).run()
            else
                runBatch(runner)
        }
        finally {
            session.destroy()
            Global.cleanUp()
            loggerContext.getTurboFilterList().remove(errorFilter)
            SysEnv.pop()
            workDir.deleteDir()
        }
        return 0
    }

    private static boolean isTerminal() {
        try {
            final proc = new ProcessBuilder('sh', '-c', '[ -t 0 ] && [ -t 1 ]')
                .redirectInput(ProcessBuilder.Redirect.INHERIT)
                .redirectOutput(ProcessBuilder.Redirect.INHERIT)
                .start()
            return proc.waitFor() == 0
        }
        catch( Exception e ) {
            return System.console() != null
        }
    }

    private static void runBatch(ReplRunner runner) {
        // replace the session handler, which would abort the session
        final previous = Signal.handle(new Signal('INT'), { Signal sig -> runner.interrupt() } as SignalHandler)
        try {
            final input = new BufferedReader(new InputStreamReader(System.in))
            final buffer = new StringBuilder()
            String line
            while( (line = input.readLine()) != null ) {
                if( !buffer.length() && line.trim() == ':exit' )
                    break
                buffer.append(line).append('\n')
                if( eval(runner, buffer.toString()) )
                    buffer.setLength(0)
            }
            if( buffer.length() )
                throw new AbortOperationException("Unexpected end of input")
        }
        finally {
            Signal.handle(new Signal('INT'), previous)
        }
    }

    /**
     * Evaluate a snippet and print the result.
     *
     * @return false if the snippet is incomplete
     */
    static boolean eval(ReplRunner runner, String source) {
        final result = runner.eval(source)
        if( result.status == ReplRunner.Status.INCOMPLETE )
            return false
        if( result.status == ReplRunner.Status.INTERRUPTED )
            System.err.println("Interrupted")
        if( result.hasValue )
            println InvokerHelper.toString(result.value)
        System.out.flush()
        System.err.flush()
        return true
    }

    /**
     * Suppress error log messages on the console, since errors
     * are reported by the REPL session.
     */
    static class ErrorFilter extends TurboFilter {
        @Override
        FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params, Throwable t) {
            return level == Level.ERROR ? FilterReply.DENY : FilterReply.NEUTRAL
        }
    }

}
