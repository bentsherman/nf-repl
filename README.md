# nf-repl

Interactive REPL for Nextflow. Each snippet is executed eagerly, including its dataflow logic:

```
nf> ch = channel.of(1, 2, 3).map { n -> n * 2 }
[2, 4, 6]
nf> ch.map { n -> n + 1 }
[3, 5, 7]
nf> v = channel.value(5)
5
```

Snippets are the kind of code that goes in an entry workflow. Script declarations (processes, workflows, functions, includes, feature flags) are not supported.

- Snippets are compiled with static typing. Type errors are reported as warnings, as with `nextflow run`, and the inferred type of each variable carries over to later snippets.
- Variables assigned without `def` are visible to later snippets. Variables declared with `def` are local to the snippet.
- A channel is printed as a list of its values, and a dataflow value as its inner value. The values of a channel variable are stored and replayed when it is used by a later snippet.
- An error or Ctrl+C cancels the current snippet. Infinite sources such as `channel.interval()` run until Ctrl+C.
- Snippets can span multiple lines and are edited as a single buffer. A line that ends inside an open bracket or string continues on the next line. History is saved to `$NXF_HOME/repl-history`.
- The prompt is colored and the input is syntax-highlighted. Set `NO_COLOR` to disable colors.

## Requirements

| Version | Minimum Nextflow version |
| ------- | ------------------------ |
| 0.2.x   | 26.10.2 |
| 0.1.x   | 26.10.2 |

The REPL relies on Nextflow internals that are not a stable API (the script compiler, `Session` igniters and operators, `CH`), so a new Nextflow release may require a new plugin release.

## Usage

```bash
nextflow plugin nf-repl:run [--<param> <value>]
```

Params can be set on the command line or in `nextflow.config` and accessed as `params.<name>`. Type `:exit` or press Ctrl+D to quit. Input can also be piped from stdin.

## Development

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

This project is licensed under the Apache License 2.0. See [COPYING](COPYING) for details.
