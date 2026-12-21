# platform-crypto: raising a key's lowest usable version (the app's raise command, KeyVersionRaise). Reads the keys'
# versions and may change min_decryption_version and nothing else: allowed_parameters refuses any other setting of
# <name>/config (deletion_allowed, exportable, min_encryption_version, ...). No rotate, trim, delete, encrypt or
# decrypt. Given to the raise run only, never to the app.
path "transit/keys/+" {
  capabilities = ["read"]
}
path "transit/keys/+/config" {
  capabilities = ["update"]
  allowed_parameters = {
    "min_decryption_version" = []
  }
}
