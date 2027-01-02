"""Replace upstream service settings without including their values in the fork patch."""
from pathlib import Path
import re

source = Path("TMessagesProj/src/main/java/org/telegram/messenger/BuildVars.java")
text = source.read_text()
for key, value in {
    "APP_ID": "BuildConfig.RELAY_API_ID",
    "APP_HASH": "BuildConfig.RELAY_API_HASH",
    "GOOGLE_AUTH_CLIENT_ID": '""',
    "SAFETYNET_KEY": '""',
    "HUAWEI_APP_ID": '""',
    "SUPPORTS_PASSKEYS": "false",
    "SUPPORTS_FPNV": "false",
    "CHECK_UPDATES": "false",
}.items():
    text, count = re.subn(rf"(public static \w+ {key} = )[^;]+;", rf"\g<1>{value};", text)
    if count != 1:
        raise SystemExit(f"Unexpected upstream declaration of {key}")
source.write_text(text)
