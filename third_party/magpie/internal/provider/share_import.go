package provider

// ReadCCSwitchProviders deliberately excludes unrelated clients and accounts.
func ReadCCSwitchProviders() ([]AppImport, error) { return readCCSwitch(ccSwitchPath()) }
