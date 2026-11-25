"""导出当前生效用例集的 expect 块，供交叉验证使用。

输出到 stdout（JSON），由调用方重定向到文件。
沙箱/CI 里 Python 可能没有写文件的权限，所以不直接写盘。

用法::

    python scripts/crosscheck-eval-migration-dump-expects.py http://127.0.0.1:8080 > expects.json
"""

import json
import sys
import urllib.request

USERNAME = 'admin'
PASSWORD = 'admin123'


def main():
    gateway = sys.argv[1] if len(sys.argv) > 1 else 'http://127.0.0.1:8080'
    gateway = gateway.rstrip('/')

    login = urllib.request.Request(
        gateway + '/api/auth/login',
        data=json.dumps({'username': USERNAME, 'password': PASSWORD}).encode(),
        headers={'Content-Type': 'application/json'})
    with urllib.request.urlopen(login, timeout=20) as response:
        body = json.loads(response.read())
    if body.get('code') != 0:
        print(f"登录失败: {body.get('message')}", file=sys.stderr)
        return 1
    token = body['data']['token']

    request = urllib.request.Request(
        gateway + '/api/ai/eval/cases/active',
        headers={'Authorization': 'Bearer ' + token})
    with urllib.request.urlopen(request, timeout=30) as response:
        body = json.loads(response.read())
    if body.get('code') != 0:
        print(f"取用例失败: {body.get('message')}", file=sys.stderr)
        return 1

    data = body.get('data') or {}
    samples = data.get('samples') or []
    if not samples:
        print('生效用例集为空', file=sys.stderr)
        return 1

    expects = {sample['id']: (sample.get('expect') or {}) for sample in samples}
    print(f'导出 {len(expects)} 条 expect', file=sys.stderr)
    print(json.dumps(expects, ensure_ascii=False, indent=1))
    return 0


if __name__ == '__main__':
    sys.exit(main())
