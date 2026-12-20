#!/usr/bin/env python3
"""生成 KernelSU（及 Magisk / APatch）在线更新用的 update.json 和 changelog.md。

模块的 module.prop 里写着
    updateJson=https://github.com/<仓库>/releases/latest/download/update.json
管理器按这个地址取“最新 Release”里的 update.json，versionCode 比已装的大就提示更新，
点更新时下载 zipUrl 的模块包，更新说明取 changelog 地址的 Markdown。

所以发版时（release.yml）把这两个文件当作 Release 附件一起传上去：
- changelog.md：CHANGELOG.md 里这个版本的那一节（也用作 Release 正文）；
- update.json：只在输出目录里已有这个版本的完整模块包时才生成，免得指向不存在的包。

用法：python3 tools/update_json.py <owner/repo> <tag> <输出目录>
"""
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def read_prop(path):
    prop = {}
    with open(path, encoding='utf-8') as f:
        for line in f.read().splitlines():
            if '=' in line and not line.startswith('#'):
                k, v = line.split('=', 1)
                prop[k.strip()] = v.strip()
    return prop


def notes_for(version):
    """CHANGELOG.md 里以 “## <版本>” 开头的那一节；没有就只写版本号。"""
    with open(os.path.join(ROOT, 'CHANGELOG.md'), encoding='utf-8') as f:
        text = f.read()
    m = re.search(rf'^## {re.escape(version)}\b.*?(?=^## |\Z)', text, re.M | re.S)
    return m.group(0).strip() if m else f'Release {version}'


def warn(msg):
    # GitHub Actions 里显示成黄色警告；本地就是普通输出
    print(f'::warning::{msg}')


def main():
    if len(sys.argv) != 4:
        sys.exit(__doc__)
    repo, tag, out = sys.argv[1:]
    prop = read_prop(os.path.join(ROOT, 'module', 'module.prop'))
    mid, version, code = prop['id'], prop['version'], int(prop['versionCode'])

    expect = f'https://github.com/{repo}/releases/latest/download/update.json'
    if prop.get('updateJson') != expect:
        warn(f'module.prop 的 updateJson 是 {prop.get("updateJson")!r}，不是 {expect}：装了这个包的手机收不到本仓库的更新')
    if tag != f'v{version}':
        warn(f'标签 {tag} 和 module.prop 的版本 {version} 对不上')

    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, 'changelog.md'), 'w', encoding='utf-8', newline='\n') as f:
        f.write(notes_for(version) + '\n')

    zipname = f'{mid}-{version}.zip'
    if not os.path.isfile(os.path.join(out, zipname)):
        print(f'{out} 里没有 {zipname}（没打完整模块包），不生成 update.json')
        return
    base = f'https://github.com/{repo}/releases/download/{tag}'
    meta = {
        'version': version,
        'versionCode': code,
        'zipUrl': f'{base}/{zipname}',
        'changelog': f'{base}/changelog.md',
    }
    with open(os.path.join(out, 'update.json'), 'w', encoding='utf-8', newline='\n') as f:
        json.dump(meta, f, ensure_ascii=False, indent=2)
        f.write('\n')
    print(json.dumps(meta, ensure_ascii=False, indent=2))


if __name__ == '__main__':
    main()
