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

import nextflow.script.dsl.Types
import nextflow.script.types.Channel
import org.codehaus.groovy.ast.ClassNode
import org.codehaus.groovy.control.CompilationFailedException
import spock.lang.Specification

/**
 * @see ReplCompiler
 */
class ReplCompilerTest extends Specification {

    ReplCompiler compiler(Map<String,ClassNode> variables = [:]) {
        return new ReplCompiler(getClass().getClassLoader(), variables)
    }

    def 'should infer the types of assigned variables' () {
        when:
        def c = compiler()
        c.compile('ch = channel.of(1, 2, 3)\nx = 42\ndef y = "local"')
        def types = c.getAssignedTypes()
        then:
        types.keySet() == ['ch', 'x'] as Set
        types.ch.getTypeClass() == Channel
        Types.getName(types.ch) == 'Channel<Integer>'
        Types.getName(types.x) == 'Integer'
    }

    def 'should type check with the types of previous variables' () {
        given:
        def first = compiler()
        first.compile('ch = channel.of(1, 2, 3)')

        when:
        def c = compiler(first.getAssignedTypes())
        c.compile('ch.map { n -> n.toUpperCase() }')
        then:
        c.getTypeErrors().size() == 1
        c.getTypeErrors()[0].getOriginalMessage().contains('toUpperCase')
    }

    def 'should allow a previous variable to be reassigned to a different type' () {
        given:
        def first = compiler()
        first.compile('ch = channel.of(1, 2, 3)')

        when:
        def c = compiler(first.getAssignedTypes())
        c.compile('ch = "hello"')
        then:
        c.getTypeErrors().isEmpty()
        Types.getName(c.getAssignedTypes().ch) == 'String'
    }

    def 'should allow a previous variable to be shadowed by a local declaration' () {
        given:
        def first = compiler()
        first.compile('ch = channel.of(1, 2, 3)')

        when:
        def c = compiler(first.getAssignedTypes())
        c.compile('def ch = 1\nch + 1')
        then:
        noExceptionThrown()
        c.getTypeErrors().isEmpty()
    }

    def 'should reject undefined variables' () {
        when:
        compiler().compile('x + 1')
        then:
        thrown(CompilationFailedException)
    }

    def 'should reject script declarations' () {
        when:
        compiler().compile(SOURCE)
        then:
        thrown(CompilationFailedException)

        where:
        SOURCE << [
            'nextflow.enable.types = true\nch = channel.of(1)',
            'def foo() { 42 }',
            'workflow { channel.of(1) }',
            "include { foo } from './foo.nf'",
        ]
    }

    def 'should detect incomplete snippets' () {
        expect:
        ReplCompiler.isIncomplete(SOURCE) == EXPECTED

        where:
        SOURCE                              | EXPECTED
        'channel.of(1).map { n ->'          | true
        'channel.of(1).map { n ->\n n * 2'  | true
        'channel.of(1, 2'                   | true
        'ch = channel.of(1, 2, 3).map {'    | true
        'ch.map {\n n -> n * 2'             | true
        'x = [\n 1,'                        | true
        'x = """\nabc'                     | true
        'x = "${y'                          | true
        "x = 'abc"                          | false
        'x = 1 # 2'                         | false
        'channel.of(1) }'                   | false
        'x = "abc'                          | true
        'channel.of(1).map { n -> n * 2 }'  | false
        'x = 1 +* 2'                        | false
        ''                                  | false
    }

}
