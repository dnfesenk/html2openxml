from io import StringIO
import os
import unittest
from unittest.mock import patch

from check_central import check_central


SERVER = """<server>
    <id>central</id>
    <username>${env.CENTRAL_TOKEN_USERNAME}</username>
    <password>${env.CENTRAL_TOKEN_PASSWORD}</password>
</server>"""


@patch.dict("os.environ", CENTRAL_TOKEN_USERNAME="test-user", CENTRAL_TOKEN_PASSWORD="test-password")
class CentralTest(unittest.TestCase):
    def test_settings_with_and_without_namespace(self):
        for namespace in ("", ' xmlns="http://maven.apache.org/SETTINGS/1.2.0"'):
            other = SERVER.replace("central", "other")
            check_central(StringIO(f"<settings{namespace}><servers>{other}{SERVER}</servers></settings>"))

    def test_requires_one_central_server(self):
        for servers in ("", SERVER.replace("central", "other"), SERVER * 2):
            with self.subTest(servers=servers), self.assertRaisesRegex(SystemExit, "one central"):
                check_central(StringIO(f"<settings><servers>{servers}</servers></settings>"))
        with self.assertRaisesRegex(SystemExit, "settings.xml"):
            check_central(StringIO("<settings>"))

    def test_requires_exported_values_and_correct_references(self):
        for name in ("CENTRAL_TOKEN_USERNAME", "CENTRAL_TOKEN_PASSWORD"):
            settings = f"<settings><servers>{SERVER}</servers></settings>"
            with patch.dict("os.environ"), self.assertRaisesRegex(SystemExit, name):
                del os.environ[name]
                check_central(StringIO(settings))
            for value in ("", "  "):
                with patch.dict("os.environ", {name: value}), self.assertRaisesRegex(SystemExit, name):
                    check_central(StringIO(settings))
            with self.assertRaisesRegex(SystemExit, name) as error:
                check_central(StringIO(settings.replace("${env." + name + "}", "private-value")))
            self.assertNotIn("private-value", str(error.exception))
