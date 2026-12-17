params.greeting
params.fromConfig
channel.of(params.greeting, params.fromConfig).map { s -> s.toUpperCase() }
