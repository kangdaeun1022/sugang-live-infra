# Smoke test: single VM, apply -> destroy -> apply -> destroy

Env: Solid Cloud (CloudStack), zone DKU, Shared Network, Small offering, Ubuntu_24.04, Terraform 1.16.4, provider cloudstack ~> 0.5.0.
Date: 2026-12-10. Measured with `time` in the shell (real).

| Step | Result | real |
|---|---|---|
| plan | 1 to add | - |
| apply (1st) | VM created | 22.6 s |
| destroy | VM expunged | 15.9 s |
| apply (2nd, recreate) | VM created, new IP | 22.0 s |
| destroy (final) | VM expunged | 2 m 16 s |

Notes
- Recreate works from code alone (no console steps). IP changes on recreate (10.0.11.30 -> 10.0.10.27), so nothing may hard-code a VM IP.
- Destroy time varies 16 s to 136 s for the same resource.
- API key and secret key were supplied only through TF_VAR_* environment variables.
