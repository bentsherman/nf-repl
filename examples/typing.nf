ch = channel.of(1, 2, 3)
ch.map { n -> n.toUpperCase() }
v = channel.value(5)
w = v.map { n -> n * 2 }
w.map { n -> n.toUpperCase() }
ch.set { y }
channel.of([1, 'a'], [1, 'b'], [2, 'c']).groupBy()
nextflow.enable.types = true
process hello {
    script:
    'echo hello'
}
