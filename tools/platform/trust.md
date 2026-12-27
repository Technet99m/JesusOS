# Private host trust

`trust.py` lets the JesusAssistant WebView open one HTTPS host whose certificate comes from a
private CA. It edits a staged copy, never the source. Without it, trust is unchanged.

Create the folder outside every repository, with mode 700 and no symlinks in its path. It holds
only these two files, each with mode 600:

- `host`: one exact lowercase domain or IPv4 address, such as `agent.example.test`. No scheme,
  port, wildcard, subdomains, loopback or IPv6.
- `ca.pem`: one public CA certificate in PEM form, with no key or other text.

Run it once, after copying the module and before checking or compiling the copy. The copy must also
have mode 700 and be outside every repository:

```sh
if [[ -n ${JESUSOS_TRUST:-} ]]; then
  python3 -IB "$manifest/tools/platform/trust.py" "$JESUSOS_TRUST" "$module"
fi
```

It adds `res/raw/jesusos_trust.pem`, `res/xml/jesusos_trust.xml` and one manifest attribute.
That host accepts only this CA, on any port. Other hosts keep Android's default CAs. Cleartext
stays off. Android turns off Certificate Transparency checks for that host, because it does so for
any CA bundled in an app. The server certificate still has to name the host or IP address.

The helper refuses an existing network config, an unexpected manifest or an invalid CA, and
exits 1. Discard the copy if it fails. Messages never include the host, certificate or paths.

The host and CA are readable in the staged copy, any retained staging evidence, the APK and any
image built from it. Keep all of them private. Rebuild before the CA expires.

Test with throwaway certificates in a new directory outside every repository:

```sh
python3 -IB tools/platform/trust_test.py /private/new-directory
```
