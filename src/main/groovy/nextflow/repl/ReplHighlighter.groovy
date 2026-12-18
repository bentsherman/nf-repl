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

import java.util.regex.Pattern

import groovy.transform.CompileStatic
import nextflow.script.parser.ScriptLexer
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.Token
import org.jline.reader.Highlighter
import org.jline.reader.LineReader
import org.jline.utils.AttributedString
import org.jline.utils.AttributedStringBuilder
import org.jline.utils.AttributedStyle

/**
 * Syntax highlighter for the REPL input, based on the
 * Nextflow script lexer.
 */
@CompileStatic
class ReplHighlighter implements Highlighter {

    static final AttributedStyle KEYWORD = AttributedStyle.BOLD.foreground(AttributedStyle.BLUE)

    static final AttributedStyle STRING = AttributedStyle.DEFAULT.foreground(AttributedStyle.GREEN)

    static final AttributedStyle LITERAL = AttributedStyle.DEFAULT.foreground(AttributedStyle.YELLOW)

    static final AttributedStyle COMMENT = AttributedStyle.DEFAULT.foreground(AttributedStyle.BRIGHT)

    private static final Set<Integer> KEYWORDS = Set.of(
        ScriptLexer.AS,
        ScriptLexer.ASSERT,
        ScriptLexer.BuiltInPrimitiveType,
        ScriptLexer.CATCH,
        ScriptLexer.DEF,
        ScriptLexer.ELSE,
        ScriptLexer.IF,
        ScriptLexer.IN,
        ScriptLexer.INSTANCEOF,
        ScriptLexer.NEW,
        ScriptLexer.RETURN,
        ScriptLexer.THROW,
        ScriptLexer.TRY,
    )

    private static final Set<Integer> STRINGS = Set.of(
        ScriptLexer.StringLiteral,
        ScriptLexer.GStringBegin,
        ScriptLexer.GStringText,
        ScriptLexer.GStringEnd,
        ScriptLexer.TdqGStringBegin,
        ScriptLexer.TdqGStringText,
        ScriptLexer.TdqGStringEnd,
    )

    private static final Set<Integer> LITERALS = Set.of(
        ScriptLexer.IntegerLiteral,
        ScriptLexer.FloatingPointLiteral,
        ScriptLexer.BooleanLiteral,
        ScriptLexer.NullLiteral,
    )

    @Override
    AttributedString highlight(LineReader reader, String buffer) {
        return highlight(buffer)
    }

    static AttributedString highlight(String buffer) {
        final sb = new AttributedStringBuilder()
        int pos = 0
        try {
            final lexer = new ScriptLexer(CharStreams.fromString(buffer))
            lexer.removeErrorListeners()
            Token token
            while( (token = lexer.nextToken()).getType() != Token.EOF ) {
                final start = token.getStartIndex()
                final end = token.getStopIndex() + 1
                if( start < pos || end > buffer.length() )
                    continue
                // whitespace skipped by the lexer
                sb.append(buffer.substring(pos, start))
                sb.styled(styleOf(token), buffer.substring(start, end))
                pos = end
            }
        }
        catch( RuntimeException | AssertionError e ) {
            // invalid or unterminated input -- leave the rest unstyled
        }
        sb.append(buffer.substring(pos))
        return sb.toAttributedString()
    }

    private static AttributedStyle styleOf(Token token) {
        final type = token.getType()
        if( KEYWORDS.contains(type) )
            return KEYWORD
        if( STRINGS.contains(type) )
            return STRING
        if( LITERALS.contains(type) )
            return LITERAL
        if( type == ScriptLexer.NL && isComment(token.getText()) )
            return COMMENT
        return AttributedStyle.DEFAULT
    }

    private static boolean isComment(String text) {
        return text.startsWith('//') || text.startsWith('/*')
    }

    @Override
    void setErrorPattern(Pattern errorPattern) {}

    @Override
    void setErrorIndex(int errorIndex) {}

}
