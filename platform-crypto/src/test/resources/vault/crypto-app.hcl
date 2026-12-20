# platform-crypto: what the app may do at runtime. Customer keys are named customer-<customer hex>,
# customer-<customer hex>-fp and, per entity, customer-<customer hex>-e-<entity hex>. The app never creates, rotates, exports or deletes keys.
path "transit/datakey/plaintext/customer-*" {
  capabilities = ["update"]
}
path "transit/decrypt/customer-*" {
  capabilities = ["update"]
}
path "transit/rewrap/customer-*" {
  capabilities = ["update"]
}
# Moving data from the customer's key to an entity's key (--rewrap-keys). update, never create: a missing key is
# not created by encrypt.
path "transit/encrypt/customer-*" {
  capabilities = ["update"]
}
path "transit/hmac/customer-*" {
  capabilities = ["update"]
}
path "transit/keys/customer-*" {
  capabilities = ["read"]
}
path "secret/data/platform/*" {
  capabilities = ["read"]
}
