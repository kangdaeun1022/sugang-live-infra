# THIRD_PARTY

Every third-party component used by this project, with version, license and source. "linked" = shipped inside the artifact; "tool" = used on the author's machine or in CI only; "runtime" = installed on a VM or in the cluster. Licenses are as published by each project. Nothing below is modified.

## Application (author's own project, copied into `app/`)
| Name | Version | License | Source | Use |
|---|---|---|---|---|
| sugang-live (author's code) | 0.2.0 | author's own, all rights reserved by author | https://hub.docker.com/r/kangdaeun/sugang-live | workload under test; written before this assignment, only the deployment is new |
| Spring Boot (web, jdbc, thymeleaf, actuator) | 3.5.6 | Apache-2.0 | https://spring.io/projects/spring-boot | linked |
| Flyway core + flyway-mysql | managed by Spring Boot 3.5.6 | Apache-2.0 (community edition) | https://github.com/flyway/flyway | linked |
| Micrometer Prometheus registry | managed by Spring Boot | Apache-2.0 | https://micrometer.io | linked |
| MySQL Connector/J | managed by Spring Boot | GPL-2.0 with FOSS exception | https://dev.mysql.com/downloads/connector/j/ | linked |
| HikariCP, Tomcat, Thymeleaf | managed by Spring Boot | Apache-2.0 | https://github.com/brettwooldridge/HikariCP | linked |
| Eclipse Temurin JRE (base image `eclipse-temurin:21-jre`) | 21 | GPL-2.0 with Classpath Exception | https://adoptium.net | container base |
| jQuery | 1.11.1 | MIT ([license notice](app/src/main/resources/META-INF/licenses/jquery-1.11.1.txt)) | [jQuery 1.11.1 source](https://github.com/jquery/jquery/tree/1.11.1), [distributed JS](https://code.jquery.com/jquery-1.11.1.min.js) | linked (`static/dku/jquery-1.11.1.min.js`) |
| jQuery UI | 1.11.4 | MIT ([license notice](app/src/main/resources/META-INF/licenses/jquery-ui-1.11.4.txt)) | [jQuery UI 1.11.4 source](https://github.com/jquery/jquery-ui/tree/1.11.4), [distributed JS](https://code.jquery.com/ui/1.11.4/jquery-ui.min.js) | linked (`static/dku/jquery-ui.min.js`, `static/dku/jquery-ui.min.css`) |

## Runtime on the cloud
| Name | Version | License | Source |
|---|---|---|---|
| Kubernetes (CKS managed cluster) | 1.32.5 | Apache-2.0 | https://kubernetes.io |
| Calico CNI (installed by the platform) | platform default | Apache-2.0 | https://www.tigera.io/project-calico |
| containerd | 1.7.18 | Apache-2.0 | https://containerd.io |
| metrics-server (Helm chart) | chart 3.14.0 | Apache-2.0 | https://github.com/kubernetes-sigs/metrics-server |
| Helm | v3, latest at install | Apache-2.0 | https://helm.sh |
| kube-prometheus-stack (Helm chart) | 96.2.0 | Apache-2.0 | [Chart source and license metadata](https://raw.githubusercontent.com/prometheus-community/helm-charts/kube-prometheus-stack-96.2.0/charts/kube-prometheus-stack/Chart.yaml), [upstream license](https://github.com/prometheus-community/helm-charts/blob/main/LICENSE) |
| Prometheus | 3.17.0 (chart default) | [Apache-2.0](https://github.com/prometheus/prometheus/blob/main/LICENSE) | [Upstream source](https://github.com/prometheus/prometheus), [chart values](https://raw.githubusercontent.com/prometheus-community/helm-charts/kube-prometheus-stack-96.2.0/charts/kube-prometheus-stack/values.yaml) |
| Grafana OSS | 13.4.0 (Grafana Helm chart 15.0.0 default) | [AGPL-3.0-only](https://github.com/grafana/grafana/blob/main/LICENSING.md) | [Upstream source](https://github.com/grafana/grafana), [chart metadata](https://raw.githubusercontent.com/grafana-community/helm-charts/grafana-15.0.0/charts/grafana/Chart.yaml) |
| MySQL Server | 8.0.46 (Ubuntu 24.04 package) | GPL-2.0 | https://www.mysql.com |
| MySQL Server (local recovery drill) | 8.0.45 (Docker `mysql:8.0` image at rehearsal time) | GPL-2.0 | https://hub.docker.com/_/mysql |
| Nginx | 1.24.0 (Ubuntu 24.04 package) | BSD-2-Clause | https://nginx.org |
| Keepalived | `1:2.2.8-1build2` in the Ubuntu 24.04 Noble archive (APT version unpinned) | [GPL-2.0-or-later](https://keepalived.org/#license) | [Ubuntu source package and copyright notice](https://packages.ubuntu.com/source/noble/keepalived), [upstream repository](https://github.com/acassen/keepalived) | runtime (installed by cloud-init for VRRP virtual IP failover on the Nginx LB VMs) |
| k6 | 1.4.0 | AGPL-3.0 | https://github.com/grafana/k6 (used unmodified as a load tool; no network service is offered from it) |
| Ubuntu Server | 24.04 | various (mostly GPL/MIT) | https://ubuntu.com |
| Debian (CKS node image, platform supplied) | 11 | various | https://www.debian.org |

## Infrastructure as code and checks (tools)
| Name | Version | License | Source |
|---|---|---|---|
| Terraform | 1.x (Homebrew) | BUSL-1.1 | https://github.com/hashicorp/terraform |
| terraform-provider-cloudstack | 0.5.0 | MPL-2.0 | https://github.com/cloudstack/terraform-provider-cloudstack |
| TFLint | latest container | MPL-2.0 | https://github.com/terraform-linters/tflint |
| Trivy | latest container | Apache-2.0 | https://github.com/aquasecurity/trivy |
| Checkov | 3.4.14 container | Apache-2.0 | https://github.com/bridgecrewio/checkov |
| Gitleaks | latest container | MIT | https://github.com/gitleaks/gitleaks |
| Conftest / Open Policy Agent | latest container | Apache-2.0 | https://github.com/open-policy-agent/conftest |
| GitHub Actions in CI (`checkout`, `setup-terraform`, `setup-tflint`, `trivy-action`, `gitleaks-action`) | see `.github/workflows/ci.yml` | MIT / MPL-2.0 / Apache-2.0 | their GitHub repositories |
| Docker Desktop / buildx | 27.5.1 | Docker Subscription Service Agreement (free for education and small use) | https://www.docker.com |
| Gradle wrapper | from `app/gradle/wrapper` | Apache-2.0 | https://gradle.org |

## Course material
| Name | License | Use |
|---|---|---|
| Course lab repository `dku-infra-course/lab1` (weeks 9-14) | no license file published | read only, as a reference for command sequences (metrics-server flags, HPA, Helm). No file copied. The W9 provider pattern (Shared Network + cloud-init) is re-implemented in `terraform/`. |
| Lecture PDFs W9-W14 | course material, not redistributed | not included in the submission |

## Not used
No third-party artwork, fonts, datasets or personal data. Test users in load tests are generated names (`u1`...`u500`); secrets in the security evidence are fake.
