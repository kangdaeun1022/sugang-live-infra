data "cloudstack_zone" "dku" {
  filter {
    name  = "name"
    value = "DKU"
  }
}

# Anchored: Ubuntu_24.04_VSCode must not match.
data "cloudstack_template" "ubuntu" {
  template_filter = "featured"
  filter {
    name  = "name"
    value = "^Ubuntu_24.04$"
  }
}

data "cloudstack_service_offering" "small" {
  filter {
    name  = "name"
    value = "Small"
  }
}

data "cloudstack_service_offering" "medium" {
  filter {
    name  = "name"
    value = "Medium"
  }
}
