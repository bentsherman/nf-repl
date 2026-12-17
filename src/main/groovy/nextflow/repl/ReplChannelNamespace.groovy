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
import java.nio.file.Path
import java.nio.file.Paths
import java.util.concurrent.atomic.AtomicLong

import groovy.transform.CompileStatic
import nextflow.Global
import nextflow.dataflow.ChannelImpl
import nextflow.dataflow.ChannelNamespace
import nextflow.extension.CH
import nextflow.file.DirWatcherV2
import nextflow.file.FileHelper
import nextflow.file.FilePatternSplitter
import nextflow.util.Duration

/**
 * Implements the `channel` namespace for REPL snippets. Infinite
 * channel sources can be stopped when a snippet is cancelled.
 */
@CompileStatic
class ReplChannelNamespace extends ChannelNamespace {

    static private ReplSession getSession() {
        return (ReplSession) Global.session
    }

    static ChannelImpl interval(String duration) {
        final millis = Duration.of(duration).toMillis()
        final timer = new Timer(true)
        final target = CH.create()
        final index = new AtomicLong()
        final task = new TimerTask() {
            @Override
            void run() {
                target.bind(index.getAndIncrement())
            }
        }
        getSession().addIgniter { -> timer.schedule(task, 0, millis) }
        getSession().addSourceCanceller { -> timer.cancel() }
        return new ChannelImpl(target)
    }

    static ChannelImpl watchPath(String filePattern, String events = 'create') {
        if( filePattern.endsWith('/') )
            filePattern += '*'
        else if( Files.isDirectory(Paths.get(filePattern)) )
            filePattern += '/*'

        final splitter = FilePatternSplitter.glob().parse(filePattern)
        final fs = FileHelper.fileSystemForScheme(splitter.scheme)
        final folder = splitter.parent
        final pattern = splitter.fileName
        final target = CH.create()
        final watcher = new DirWatcherV2('glob', folder, pattern, pattern.startsWith('*'), events, fs)
        watcher.onComplete { -> target.bind(CH.stop()) }
        getSession().addIgniter { ->
            watcher.apply { Path file -> target.bind(file.toAbsolutePath()) }
        }
        getSession().addSourceCanceller { -> watcher.terminate() }
        return new ChannelImpl(target)
    }

}
