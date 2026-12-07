# Providers

The definitions of the model providers Porelo reaches, one YAML file each under `definitions/`, packaged as
`porelo-providers`. `-Pdist verify` builds a `.deb` and an `.rpm` that install them into
`/usr/share/porelo/providers`, where Porelo reads them; porelo's own packages depend on this one.
