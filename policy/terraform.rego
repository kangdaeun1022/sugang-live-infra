package main

import rego.v1

# Rule 1: variables that look like secrets must be marked sensitive.
# public keys and file paths are not secrets (e.g. ssh_public_key_path)
secretish(name) if {
	regex.match("(?i)(key|password|secret|token)", name)
	not regex.match("(?i)(public|path)", name)
}

deny contains msg if {
	some name, v in input.variable
	secretish(name)
	not is_sensitive(v)
	msg := sprintf("variable %q looks like a secret and must set sensitive = true", [name])
}

# hcl2 parser wraps each block in an array.
is_sensitive(v) if v[0].sensitive == true

is_sensitive(v) if v.sensitive == true
