# nf-repl

Contributions are welcome. Fork [this repository](https://github.com/bentsherman/nf-repl) and open a pull request to propose changes. Consider submitting an [issue](https://github.com/bentsherman/nf-repl/issues/new) to discuss any proposed changes with the maintainers before submitting a pull request.

## Development

Build the plugin and run the unit tests:

```bash
make assemble
make test
```

Install the plugin to your local environment and run it:

```bash
make install
nextflow plugin nf-repl@<version>:run
```

## Testing

Run the end-to-end tests against the installed plugin:

```bash
examples/test.sh
```

Each `examples/<name>.nf` file is piped into the REPL, one snippet per line, and the output is compared with `examples/<name>.out`. A `<name>.config` file is passed with `-c`, and a `<name>.args` file is passed as command-line arguments. Run `UPDATE=1 examples/test.sh` to regenerate the expected output, and review the diff.

Run the interactive console tests (multi-line editing, history, Ctrl+C and Ctrl+D) in a pseudo-terminal:

```bash
scripts/interactive-test.py
```

These tests are timing-based, so they are not run in CI. Run them before a release.

Both scripts use `nextflow` from the `PATH` and honour `NXF_HOME` and `NXF_VER`, e.g. `NXF_VER=26.10.2 examples/test.sh` to test the minimum supported version.

## Publishing

Follow these steps to package, upload, and publish the plugin:

1. Update the version in `VERSION`, and the requirements table in the README if the minimum Nextflow version changed.

2. Make a release commit, e.g. "Release 0.1.0".

3. Run `make release` to build and publish the plugin.

4. Make a [GitHub release](https://github.com/bentsherman/nf-repl/releases).
