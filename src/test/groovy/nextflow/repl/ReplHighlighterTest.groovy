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

import org.jline.utils.AttributedStyle
import spock.lang.Specification

class ReplHighlighterTest extends Specification {

    private static AttributedStyle styleAt(String source, String word) {
        ReplHighlighter.highlight(source).styleAt(source.indexOf(word))
    }

    def 'should highlight tokens' () {
        given:
        def source = 'def x = channel.of(1, 2.5, true, null).map { n -> "n=${n}" } // done'

        expect:
        ReplHighlighter.highlight(source).toString() == source
        styleAt(source, 'def') == ReplHighlighter.KEYWORD
        styleAt(source, 'channel') == AttributedStyle.DEFAULT
        styleAt(source, '1,') == ReplHighlighter.LITERAL
        styleAt(source, '2.5') == ReplHighlighter.LITERAL
        styleAt(source, 'true') == ReplHighlighter.LITERAL
        styleAt(source, 'null') == ReplHighlighter.LITERAL
        styleAt(source, '"n=') == ReplHighlighter.STRING
        styleAt(source, '// done') == ReplHighlighter.COMMENT
    }

    def 'should preserve text of incomplete or invalid input' () {
        expect:
        ReplHighlighter.highlight(SOURCE).toString() == SOURCE

        where:
        SOURCE << [
            'x = "abc',
            "x = 'abc",
            'x = """\nabc',
            'ch.map {\n  n -> n * 2',
            'x = 1 # 2',
            'channel.of(1) }',
            '',
        ]
    }

}
