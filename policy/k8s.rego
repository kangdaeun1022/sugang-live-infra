package main

import rego.v1

# Rule 2: every container of a Deployment must set CPU and memory limits (noisy-neighbour protection).
deny contains msg if {
	input.kind == "Deployment"
	some c in input.spec.template.spec.containers
	not c.resources.limits.memory
	msg := sprintf("container %q has no memory limit", [c.name])
}

deny contains msg if {
	input.kind == "Deployment"
	some c in input.spec.template.spec.containers
	not c.resources.limits.cpu
	msg := sprintf("container %q has no cpu limit", [c.name])
}

# Rule 3: pods must not run as root.
deny contains msg if {
	input.kind == "Deployment"
	not input.spec.template.spec.securityContext.runAsNonRoot
	msg := "pod securityContext.runAsNonRoot must be true"
}
