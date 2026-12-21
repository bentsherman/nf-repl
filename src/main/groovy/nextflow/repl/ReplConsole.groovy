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

import groovy.transform.CompileStatic
import nextflow.Const
import org.jline.reader.CompletingParsedLine
import org.jline.reader.EOFError
import org.jline.reader.EndOfFileException
import org.jline.reader.LineReader
import org.jline.reader.LineReaderBuilder
import org.jline.reader.Parser
import org.jline.reader.UserInterruptException
import org.jline.terminal.Terminal
import org.jline.terminal.TerminalBuilder
import org.jline.utils.AttributedString
import org.jline.utils.AttributedStyle

/**
 * Interactive console for the REPL, with multi-line editing
 * and persistent history.
 */
@CompileStatic
class ReplConsole {

    static private final String PROMPT = 'nf> '

    static private final String CONTINUATION_PROMPT = '... '

    // how long to show the matching bracket when a closing bracket is typed (default: 500 ms)
    static private final long BLINK_MATCHING_PAREN_MILLIS = 150

    private ReplRunner runner

    ReplConsole(ReplRunner runner) {
        this.runner = runner
    }

    void run() {
        final terminal = createTerminal()
        // cancel the running snippet on Ctrl+C
        terminal.handle(Terminal.Signal.INT, { Terminal.Signal sig -> runner.interrupt() } as Terminal.SignalHandler)

        final color = useColor(terminal)
        final prompt = styled(PROMPT, color, terminal)

        final builder = LineReaderBuilder.builder()
            .terminal(terminal)
            .appName('nextflow')
            .parser(new SnippetParser())
            .variable(LineReader.HISTORY_FILE, Const.APP_HOME_DIR.resolve('repl-history'))
            .variable(LineReader.SECONDARY_PROMPT_PATTERN, styled(CONTINUATION_PROMPT, color, terminal))
            .variable(LineReader.BLINK_MATCHING_PAREN, BLINK_MATCHING_PAREN_MILLIS)
            .option(LineReader.Option.DISABLE_EVENT_EXPANSION, true)
            .option(LineReader.Option.INSERT_TAB, true)
        if( color )
            builder.highlighter(new ReplHighlighter())
        final reader = builder.build()

        try {
            terminal.writer().println("Nextflow REPL -- type :exit or press Ctrl+D to quit")
            terminal.flush()
            while( true ) {
                String source = null
                try {
                    source = reader.readLine(prompt)
                }
                catch( UserInterruptException e ) {
                    // discard the current input
                    continue
                }
                catch( EndOfFileException e ) {
                    break
                }
                if( source.trim() == ':exit' )
                    break
                ReplCommand.eval(runner, source)
            }
        }
        finally {
            reader.getHistory().save()
            terminal.close()
        }
    }

    private static boolean useColor(Terminal terminal) {
        return !System.getenv('NO_COLOR') && terminal.getType() != Terminal.TYPE_DUMB && terminal.getType() != Terminal.TYPE_DUMB_COLOR
    }

    private static String styled(String text, boolean color, Terminal terminal) {
        if( !color )
            return text
        return new AttributedString(text, AttributedStyle.BOLD.foreground(AttributedStyle.MAGENTA)).toAnsi(terminal)
    }

    /**
     * Create the system terminal using the exec provider (stty), which
     * does not load native libraries. The context class loader must
     * see the plugin classes so that jline can find the provider.
     */
    private static Terminal createTerminal() {
        final thread = Thread.currentThread()
        final previous = thread.getContextClassLoader()
        thread.setContextClassLoader(ReplConsole.class.getClassLoader())
        try {
            return TerminalBuilder.builder()
                .system(true)
                .provider('exec')
                .nativeSignals(true)
                .build()
        }
        finally {
            thread.setContextClassLoader(previous)
        }
    }

    /**
     * Parser that requests more input when the snippet is incomplete,
     * so that the snippet can be edited as a single multi-line buffer.
     */
    static class SnippetParser implements Parser {

        @Override
        CompletingParsedLine parse(String line, int cursor, Parser.ParseContext context) {
            if( context == Parser.ParseContext.ACCEPT_LINE && ReplCompiler.isIncomplete(line) )
                throw new EOFError(-1, -1, 'Incomplete snippet')
            return new SnippetLine(line, cursor)
        }
    }

    static class SnippetLine implements CompletingParsedLine {
        private final String line
        private final int cursor

        SnippetLine(String line, int cursor) {
            this.line = line
            this.cursor = cursor
        }

        @Override String word() { '' }
        @Override int wordCursor() { 0 }
        @Override int wordIndex() { 0 }
        @Override List<String> words() { List.<String>of() }
        @Override String line() { line }
        @Override int cursor() { cursor }
        @Override CharSequence escape(CharSequence candidate, boolean complete) { candidate }
        @Override int rawWordCursor() { 0 }
        @Override int rawWordLength() { 0 }
    }

}
