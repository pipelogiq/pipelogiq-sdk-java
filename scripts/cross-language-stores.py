#!/usr/bin/env python3
"""Real .NET -> Java -> .NET sessions/memory over Lab Redis/PostgreSQL, without publishing."""
from __future__ import annotations
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.parse
import uuid
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]

def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--env', type=Path, default=ROOT.parent / 'pipelogiq-sdk-lab/artifacts/env.json')
    parser.add_argument('--dotnet', type=Path)
    args = parser.parse_args()
    values = json.loads(args.env.read_text())
    uri = urllib.parse.urlparse(values['PIPELOGIQ_TEST_DATABASE_URL'])
    redis = values['PIPELOGIQ_TEST_REDIS']
    if uri.scheme not in {'postgres', 'postgresql'} or uri.hostname not in {'127.0.0.1', 'localhost', '::1'} or not re.fullmatch(r'(127\.0\.0\.1|localhost):[0-9]+', redis):
        raise SystemExit('Cross-language fixtures require loopback Lab services')
    # Derive both clients from one checked destination. Do not trust an unrelated
    # Npgsql connection string merely because the separate PostgreSQL URI is local.
    def quote(value: str) -> str:
        return '"' + value.replace('"', '""') + '"'
    pg_user, pg_password = urllib.parse.unquote(uri.username or ''), urllib.parse.unquote(uri.password or '')
    pg_database = urllib.parse.unquote(uri.path.lstrip('/'))
    pg_port = uri.port or 5432
    pg_connection = ';'.join(f'{key}={quote(str(value))}' for key, value in {
        'Host': uri.hostname, 'Port': pg_port, 'Username': pg_user,
        'Password': pg_password, 'Database': pg_database}.items())
    jdbc_host = f'[{uri.hostname}]' if ':' in uri.hostname else uri.hostname
    env = {key: os.environ[key] for key in ('PATH', 'HOME', 'TMPDIR', 'LANG', 'LC_ALL', 'JAVA_HOME') if key in os.environ}
    env.update(PIPELOGIQ_TEST_REDIS=redis, PIPELOGIQ_TEST_POSTGRES=pg_connection,
               PIPELOGIQ_JAVA_REDIS_URL='redis://' + redis,
               PIPELOGIQ_JAVA_POSTGRES_URL=f'jdbc:postgresql://{jdbc_host}:{pg_port}{uri.path}',
               PIPELOGIQ_JAVA_POSTGRES_USER=pg_user,
               PIPELOGIQ_JAVA_POSTGRES_PASSWORD=pg_password,
               PIPELOGIQ_CROSS_LANGUAGE_PREFIX='java-net-interop-' + uuid.uuid4().hex + '-🚢',
               DOTNET_NOLOGO='1', DOTNET_CLI_TELEMETRY_OPTOUT='1')
    if 'NUGET_PACKAGES' in values:
        env['NUGET_PACKAGES'] = values['NUGET_PACKAGES']
    dotnet = args.dotnet or Path('/tmp/pipelogiq-sdk-audit-20260916/dotnet8/dotnet')
    if not dotnet.is_file():
        dotnet = Path(shutil.which('dotnet') or '')
    if not dotnet.is_file():
        raise SystemExit('A .NET SDK is required; pass --dotnet')
    env['DOTNET_ROOT'] = str(dotnet.resolve().parent)
    fixture = ROOT / 'integration-tests/dotnet/StoreInterop.csproj'
    subprocess.run([str(dotnet), 'build', str(fixture), '--nologo', '-v:q'], cwd=ROOT, env=env, check=True)
    dll = fixture.parent / 'bin/Debug/net8.0/StoreInterop.dll'
    def phase(name: str) -> None:
        subprocess.run([str(dotnet), str(dll), name], cwd=ROOT, env=env, check=True)
    try:
        phase('write')
        report = ROOT / 'integration-tests/target/surefire-reports/TEST-io.pipelogiq.sdk.integration.CrossLanguageStoresTest.xml'
        report.unlink(missing_ok=True)
        subprocess.run([str(ROOT / 'mvnw'), '-q', '-pl', 'integration-tests', '-am',
                        '-Dtest=CrossLanguageStoresTest', '-Dsurefire.failIfNoSpecifiedTests=false', 'test'],
                       cwd=ROOT, env=env, check=True)
        result = ET.parse(report).getroot()
        if any(int(result.get(k, '0')) for k in ('failures', 'errors', 'skipped')) or int(result.get('tests', '0')) != 2:
            raise RuntimeError('Expected exactly two executed interoperability tests with no skips')
        phase('verify')
        print('PASS: both SDKs exchanged and verified sessions + memory in both databases.')
        return 0
    finally:
        phase('cleanup')

if __name__ == '__main__':
    raise SystemExit(main())
