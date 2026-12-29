#!/usr/bin/env python3
"""Check the local Central server configuration without sending or displaying credentials."""

import os
from pathlib import Path
import xml.etree.ElementTree as ET


def check_central(settings):
    try:
        root = ET.parse(settings).getroot()
    except (OSError, ET.ParseError, LookupError, ValueError):
        raise SystemExit("Cannot read Maven settings.xml as XML") from None

    servers = [server for server in root.findall("{*}servers/{*}server")
               if server.findtext("{*}id", "").strip() == "central"]
    if root.tag.split("}")[-1] != "settings" or len(servers) != 1:
        raise SystemExit("Expected exactly one central server in Maven settings.xml")
    for field in ("username", "password"):
        name = "CENTRAL_TOKEN_" + field.upper()
        if servers[0].findtext(f"{{*}}{field}", "").strip() != "${env." + name + "}":
            raise SystemExit(f"The central server {field} must reference {name}")
        if not os.environ.get(name, "").strip():
            raise SystemExit(f"Missing or empty {name}")


if __name__ == "__main__":
    check_central(Path.home() / ".m2" / "settings.xml")
