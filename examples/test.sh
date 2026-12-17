#!/bin/bash
#
# Run each example snippet file through the REPL and compare the output
# with the expected output in <name>.out. Set UPDATE=1 to regenerate the
# expected output. Also checks that SIGINT cancels a running snippet.
#
cd "$(dirname "$0")"

exit_status=0

NXF_CMD=${NXF_CMD:-nextflow}
NXF_FILES=${*:-'*.nf'}
REPL_VER=$(cat ../VERSION)
export NXF_AGENT_MODE=false

# download the Nextflow runtime up front so that it doesn't show up in the output
$NXF_CMD -v > /dev/null

repl() {
    $NXF_CMD -q $1 plugin "nf-repl@$REPL_VER:run" ${@:2}
}

for snippets in $NXF_FILES ; do
    name=$(basename $snippets .nf)
    opts=""
    [[ -f $name.config ]] && opts="-c $name.config"
    args=""
    [[ -f $name.args ]] && args=$(cat $name.args)

    echo "> Running test: $snippets"
    actual=$(repl "$opts" $args < $snippets 2>&1)
    status=$?
    if [[ $UPDATE == 1 ]]; then
        echo "$actual" > $name.out
    elif ! diff <(echo "$actual") $name.out ; then
        echo "  FAILED: output differs from $name.out"
        exit_status=1
    fi
    [ $status -eq 0 ] || { echo "  FAILED: exit status $status" ; exit_status=$status ; }
done

if [[ -z $* ]]; then
    echo "> Running test: interrupt"
    set -m
    fifo=$(mktemp -u) ; mkfifo $fifo
    out=$(mktemp)
    repl "" < $fifo > $out 2>&1 &
    pid=$!
    exec 3> $fifo
    echo 'ch = channel.of(1, 2, 3)' >&3
    echo 'channel.interval("100ms").view()' >&3
    sleep 5
    kill -INT $(pgrep -P $pid java || echo $pid)
    sleep 2
    echo 'ch.map { n -> n + 1 }' >&3
    exec 3>&-
    wait $pid
    status=$?
    set +m
    if ! grep -q '^Interrupted' $out || ! grep -q '^\[2, 3, 4\]$' $out || [ $status -ne 0 ]; then
        echo "  FAILED: SIGINT did not cancel the running snippet (exit status $status)"
        cat $out
        exit_status=1
    fi
    rm -f $fifo $out
fi

rm -rf .nextflow* work

[ $exit_status -eq 0 ] || false
