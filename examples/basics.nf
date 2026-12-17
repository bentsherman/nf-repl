ch = channel.of(1, 2, 3).map { n -> n * 2 }
ch.map { n -> n + 1 }
ch.view()
v = channel.value(5)
v.map { n -> n * 2 }
ch.reduce { a, b -> a + b }
def x = 1
x
ch.map { n ->
    n * 100
}
channel.of(1, 0).map { n -> 10 / n }
ch.collect()
r = ch.branch { n -> small: n < 3 ; big: true }
r.big.map { n -> n * 10 }
files = channel.fromPath('data/*.txt').collect().map { fs -> fs.collect { f -> f.name }.toSorted() }
files.map { names -> names.size() }
ch = 'hello'
ch
def ch = 1
ch
