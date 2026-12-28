#!/usr/bin/env python3
"""Bilingual UI text audit (offline, no camera).

1. Every Chinese string literal in the product code (android/ except the
   diagnostics probes, which are not in the release APK) is either wrapped in
   I18n.t(...)/I18n.f(...)/I18n.pick(...) or listed below with the reason it
   stays unwrapped.
2. Every wrapped text and every id drawn through I18n.t(constant) has an
   English entry in I18n.PAIRS; PAIRS has no entry that nothing uses.
3. Every character of the English text is in the bundled UIFONT.TTF (needs
   fontTools from requirements-dev.txt; skipped with a notice otherwise).

Placeholder, whitespace and duplicate checks of PAIRS run in I18nTest.java.
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parents[1]
CJK = re.compile(r'[　-〿一-鿿＀-￯]')
LITERAL = re.compile(r'"((?:[^"\\]|\\.)*)"')
WRAPS = ('I18n.t(', 'I18n.f(', 'I18n.pick(')

# Ids: kept in Chinese in code (compared, stored or class-level constants)
# and drawn through I18n.t(...) where they are shown. They need an entry.
IDS = {
    'android/ui/LibraryHome.java': ['语言', '字体大小', '导入 LUT', '应用内相册', '保存方式', '照片规格', '拍摄底色', '极速调色', '极速抓拍', '界面动效', '导出诊断日志', '使用说明', '退出应用'],
    'android/app/LibraryActivity.java': ['照片规格', '画幅比例', '照片像素', 'JPEG 画质', '等待导入', '导入 LUT', '应用内相册', '保存方式', '拍摄底色',
                                         '极速调色', '极速抓拍', '界面动效', '导出诊断日志', '使用说明', '退出应用', '测试连接', '自定义 LUT'],
    'android/storage/LutCategories.java': ['全部', '常用', '收藏', '自定义', '预装'],
    'android/ui/CompositionGrid.java': ['关', '九宫格', '九宫格＋对角线', '方形网格', '中心十字'],
    'android/ui/PhotoHud.java': ['拍摄', '显影', '调色', '保存', '仅本次拍摄生效，退出后恢复'],
    'android/capture/ViewfinderControls.java': ['由机身转盘控制', '请使用机身曝光补偿转盘'],
    'android/capture/CaptureBaseLook.java': ['如相机开启了图片配置文件（PP），请先在相机菜单中关闭：PP 会改变成片底色，应用无法读取'],
    'android/capture/FilterStorePolicy.java': ['当前机身固件仅支持原生画幅与尺寸，已停用缩小/裁切以保证稳定'],
    'android/storage/LibraryChangedException.java': ['存储卡已更换或格式化'],
}
# Ids whose parts are translated (I18n.parts on "已导入 · name").
PART_IDS = {
    'android/app/LibraryActivity.java': ['已存在 · ', '已导入 · ', '失败 · '],
}
# Not shown as such: matched against messages, a flag, a stored default
# name, or the bilingual 语言 / Language row itself.
INTERNAL = {
    'android/app/LibraryActivity.java': ['失败'],
    'android/capture/PreJpegProbeActivity.java': ['接口等待', '阶段：', '当前内存布局尚未适配：diagnostic ', '接口等待超过 25 秒\n请保留当前页面，读取日志。'],
    'android/ui/CaptureStartupError.java': ['内存布局尚未适配'],
    'android/storage/LibraryChangedException.java': ['（', '）'],
    'android/storage/LutLibrary.java': ['未命名 LUT'],
}
# Built-in catalog values (CATALOG.JSN group/source parts) shown through I18n.
CATALOG_KEYS = ['胶片', '仿机型', '用户指定', '预装']
# Parts of PART_IDS.
PART_KEYS = ['已存在', '已导入', '失败']


def strip_comments(src):
    out, i, n = [], 0, len(src)
    while i < n:
        if src.startswith('//', i):
            j = src.find('\n', i)
            i = n if j < 0 else j
            continue
        if src.startswith('/*', i):
            j = src.find('*/', i + 2)
            out.append(re.sub(r'[^\n]', ' ', src[i:j + 2]))
            i = j + 2
            continue
        if src[i] in '"\'':
            quote, j = src[i], i + 1
            while src[j] != quote:
                j += 2 if src[j] == '\\' else 1
            out.append(src[i:j + 1])
            i = j + 1
            continue
        out.append(src[i])
        i += 1
    return ''.join(out)


def unescape(text):
    return re.sub(r'\\(.)', lambda m: {'n': '\n', 't': '\t'}.get(m.group(1), m.group(1)), text)


def literals(path):
    src = strip_comments(path.read_text(encoding='utf-8'))
    for m in LITERAL.finditer(src):
        text = unescape(m.group(1))
        if CJK.search(text):
            yield src[:m.start()].rstrip(), text, src.count('\n', 0, m.start()) + 1


def pairs():
    src = strip_comments((ROOT / 'android/ui/I18n.java').read_text(encoding='utf-8'))
    body = src[src.index('PAIRS={'):]
    body = body[:body.index('};')]
    items = [unescape(m.group(1)) for m in LITERAL.finditer(body)]
    if len(items) % 2:
        raise SystemExit('I18n.PAIRS has an odd number of strings')
    return dict(zip(items[0::2], items[1::2])), items


def main():
    table, items = pairs()
    errors, used = [], set()
    files = sorted(p for p in (ROOT / 'android').rglob('*.java')
                   if 'diagnostics' not in p.parts and p.name != 'I18n.java')
    for path in files:
        rel = path.relative_to(ROOT).as_posix()
        allowed = set(IDS.get(rel, [])) | set(PART_IDS.get(rel, [])) | set(INTERNAL.get(rel, []))
        for before, text, line in literals(path):
            if before.endswith('I18n.pick('):
                continue
            if before.endswith(WRAPS[:2]):
                used.add(text)
                if text not in table:
                    errors.append(f'{rel}:{line}: no English for {text!r}')
            elif text not in allowed:
                errors.append(f'{rel}:{line}: Chinese text not wrapped in I18n.t/f: {text!r}')
    needed = {t for group in IDS.values() for t in group} | set(CATALOG_KEYS) | set(PART_KEYS)
    for text in sorted(needed):
        used.add(text)
        if text not in table:
            errors.append(f'id {text!r} has no English entry')
    for text in table:
        if text not in used:
            errors.append(f'I18n.PAIRS entry not used anywhere: {text!r}')
    try:
        from fontTools.ttLib import TTFont
    except ImportError:
        print('NOTICE fontTools missing: glyph coverage not checked')
    else:
        cmap = TTFont(str(ROOT / 'android-assets/UIFONT.TTF')).getBestCmap()
        for zh, en in table.items():
            missing = sorted({c for c in en if c not in '\n' and ord(c) not in cmap})
            if missing:
                errors.append(f'UIFONT.TTF lacks {missing} for {en!r}')
        # Symbols the UI draws. U+2022 (bullet) is not in the font; the UI
        # uses the middle dot (·) and ● instead, so no text may contain it.
        for c in 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789±°/:%→←↑↓·●★³–…+&.,()"':
            if ord(c) not in cmap:
                errors.append(f'UIFONT.TTF lacks {c!r}')
        if any('\u2022' in en for en in table.values()):
            errors.append('English text uses U+2022, which UIFONT.TTF lacks; use ·')
    for e in errors:
        print('FAIL', e)
    if errors:
        return 1
    print(f'PASS bilingual UI text: {len(table)} entries, {len(used)} used, every Chinese literal wrapped or listed, English glyphs in UIFONT.TTF')
    return 0


if __name__ == '__main__':
    sys.exit(main())
