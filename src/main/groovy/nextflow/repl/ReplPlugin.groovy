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
import nextflow.cli.PluginExecAware
import nextflow.exception.AbortOperationException
import nextflow.plugin.BasePlugin
import org.pf4j.PluginWrapper

/**
 * Entry point of the nf-repl plugin, which provides the
 * `nextflow plugin nf-repl:run` command.
 */
@CompileStatic
class ReplPlugin extends BasePlugin implements PluginExecAware {

    static final String COMMAND = 'run'

    ReplPlugin(PluginWrapper wrapper) {
        super(wrapper)
    }

    /**
     * Run the REPL by default, i.e. `nextflow plugin nf-repl`.
     * Only used by Nextflow versions that support default commands.
     */
    String getDefaultCommand() {
        return COMMAND
    }

    @Override
    int exec(String pluginId, String cmd, List<String> args) {
        return exec(pluginId, cmd, args, [:])
    }

    @Override
    int exec(String pluginId, String cmd, List<String> args, Map config) {
        if( cmd != COMMAND ) {
            final reason = cmd ? "Invalid command '${pluginId}${CMD_SEP}${cmd}'" : "Missing command"
            throw new AbortOperationException("${reason} -- usage: nextflow plugin ${pluginId}${CMD_SEP}${COMMAND}")
        }
        return new ReplCommand(config, args).run()
    }

}
