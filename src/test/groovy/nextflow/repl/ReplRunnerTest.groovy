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

import java.nio.file.Path

import nextflow.repl.ReplRunner.Status
import spock.lang.Specification
import spock.lang.TempDir
import spock.lang.Timeout

/**
 * @see ReplRunner
 */
@Timeout(60)
class ReplRunnerTest extends Specification {

    @TempDir
    Path root

    ReplRunner runner

    def setup() {
        final session = new ReplSession([workDir: root.resolve('work').toString()])
        session.setBaseDir(root)
        session.init(null)
        runner = new ReplRunner(session)
    }

    def cleanup() {
        runner.session.classesDir?.deleteDir()
    }

    def 'should evaluate a channel eagerly and replay it in later snippets' () {
        when:
        def result = runner.eval('ch = channel.of(1, 2, 3).map { n -> n * 2 }')
        then:
        result.status == Status.OK
        result.value == [2, 4, 6]

        when:
        result = runner.eval('ch.map { n -> n + 1 }')
        then:
        result.status == Status.OK
        result.value == [3, 5, 7]

        when:
        result = runner.eval('ch.mix(ch).toSortedList()')
        then:
        result.value == [2, 2, 4, 4, 6, 6]
    }

    def 'should evaluate a dataflow value as its inner value' () {
        when:
        runner.eval('v = channel.value(5)')
        def result = runner.eval('v.map { n -> n * 2 }')
        then:
        result.status == Status.OK
        result.value == 10
    }

    def 'should persist plain variables and resolve them in closures' () {
        when:
        runner.eval('k = 3')
        def result = runner.eval('channel.of(1, 2).map { n -> n * k }')
        then:
        result.value == [3, 6]
        runner.variables.k == 3
    }

    def 'should evaluate a multi-channel output as a map of lists' () {
        when:
        def result = runner.eval('channel.of(1, 2, 3).branch { n -> small: n < 2 ; big: true }')
        then:
        result.value == [small: [1], big: [2, 3]]
    }

    def 'should not return a value for statements without a result' () {
        when:
        def result = runner.eval('println "hello"')
        then:
        result.status == Status.OK
        !result.hasValue
    }

    def 'should keep def declarations local to the snippet' () {
        when:
        def result = runner.eval('def x = 1')
        then:
        result.status == Status.OK
        !runner.variables.containsKey('x')

        when:
        result = runner.eval('x')
        then:
        result.status == Status.ERROR
    }

    def 'should evaluate snippets with static typing' () {
        when:
        runner.eval('ch = channel.of(1, 2)')
        runner.eval('v = channel.value(5)')
        then:
        runner.eval('ch.getClass().getSimpleName()').value == 'ChannelImpl'
        runner.eval('v.getClass().getSimpleName()').value == 'ValueImpl'
        runner.eval('ch.set { y }').status == Status.ERROR
    }

    def 'should allow a variable to be reassigned to a different type' () {
        when:
        runner.eval('ch = channel.of(1, 2)')
        def result = runner.eval('ch = "hello"')
        then:
        result.status == Status.OK
        runner.eval('ch').value == 'hello'
    }

    def 'should allow a variable to be shadowed by a local declaration' () {
        when:
        runner.eval('ch = channel.of(1, 2)')
        def result = runner.eval('def ch = 3\nch + 1')
        then:
        result.value == 4
        runner.eval('ch').value == [1, 2]
    }

    def 'should request more input for an incomplete snippet' () {
        expect:
        runner.eval('channel.of(1).map { n ->\n').status == Status.INCOMPLETE
        runner.eval('channel.of(1).map { n ->\n  n * 2\n}\n').value == [2]
    }

    def 'should reject script declarations' () {
        expect:
        runner.eval('def foo() { 42 }').status == Status.ERROR
        runner.eval('workflow { channel.of(1) }').status == Status.ERROR
    }

    def 'should recover from an operator error' () {
        when:
        def result = runner.eval('ch = channel.of(1, 0).map { n -> 10 / n }')
        then:
        result.status == Status.ERROR
        !runner.variables.containsKey('ch')

        when:
        result = runner.eval('ch = channel.of(1, 2)')
        then:
        result.status == Status.OK
        result.value == [1, 2]
    }

    def 'should report the snippet line of a runtime error' () {
        expect:
        ReplSession.formatError(error()) == 'ERROR ~ Division by zero (snippet line 2)'
    }

    private Throwable error() {
        def compiler = new ReplCompiler(getClass().getClassLoader(), [:])
        def main = compiler.compile('x = 1\nx / 0')
        try {
            runner.session.binding.setSession(runner.session)
            ((nextflow.script.BaseScript) org.codehaus.groovy.runtime.InvokerHelper.createScript(main, runner.session.binding)).run()
        }
        catch( Throwable e ) {
            return e
        }
        return null
    }

    def 'should interrupt an endless snippet' () {
        given:
        def result = null
        def thread = Thread.start { result = runner.eval("ticks = channel.interval('50ms').map { n -> n }") }

        when:
        sleep 500
        runner.interrupt()
        thread.join(10_000)
        then:
        !thread.isAlive()
        result.status == Status.INTERRUPTED
        !runner.variables.containsKey('ticks')

        when:
        result = runner.eval("channel.interval('10ms').take(3)")
        then:
        result.status == Status.OK
        result.value == [0, 1, 2]
    }

}
