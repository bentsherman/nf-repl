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

import nextflow.exception.AbortOperationException
import spock.lang.Specification

/**
 * @see ReplCommand
 */
class ReplCommandTest extends Specification {

    def 'should parse params' () {
        expect:
        new ReplCommand([:], ARGS).@params == EXPECTED

        where:
        ARGS                                   | EXPECTED
        []                                     | [:]
        ['--greeting', 'hello']                | [greeting: 'hello']
        ['--greeting=hello', '--n', '1']       | [greeting: 'hello', n: '1']
        ['--flag', '--greeting', 'hi']         | [flag: 'true', greeting: 'hi']
    }

    def 'should reject invalid arguments' () {
        when:
        new ReplCommand([:], ['foo'])
        then:
        thrown(AbortOperationException)
    }

}
