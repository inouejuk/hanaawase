"""Build the STEP10-C offline packet from the archived B run. Python standard library only."""
import csv
import hashlib
import json
from pathlib import Path
import shutil
import sqlite3
import sys
from zipfile import ZIP_DEFLATED, ZipFile

SRC = Path(__file__).resolve().parent
ROOT = SRC.parent
BASE = ROOT / 'build/phase2-verification'
B = BASE / 'step10-b/20261217-0327'
FINAL = B / 'candidate-final'
C = BASE / 'step10-c'
KIT = C / 'kit'
JAR = 'hanaawase-1.0.0.jar'
SHA = '7a3a9ec79516f6cc3de1c77689928069f9b6e37ec6e3ff0c0a44c35a50f5411b'
ALL = BASE / 'runs/20261218-080617-207-All'
OLD = ROOT / 'build/tmp/step05-6/old-six-1145427950652607255'
FIXTURES = {
    'Q100.db': (B / 'perf02/Q100.db', 'df9306f504e350af711c88f60b894959b8c5bc6d432967824a7bbdfc0424809e', 1200),
    'updated.db': (OLD / 'home/.hanaawase/data/hanaawase.db', 'ef66f0b21702b639c55b13cf7613943b42c839a1407fe5b5aec1ddb8f08e0f4c', 1),
    'restored.db': (B / 'recovery02/restored.db', '834bb4775b6ff57d11193d687c05d8386d98c682a08353d1d76ad137dba997cf', 3),
}


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(path):
    with path.open('rb') as handle:
        return hashlib.file_digest(handle, 'sha256').hexdigest()


def read_csv(path):
    with path.open(encoding='utf-8-sig', newline='') as handle:
        return list(csv.DictReader(handle))


def write_csv(path, rows):
    with path.open('w', encoding='utf-8-sig', newline='') as handle:
        csv.writer(handle).writerows(rows)


def runtime():
    require(not KIT.exists(), 'kit already exists. Keep previous files and results.')
    require(digest(FINAL / JAR) == SHA and SHA in (ALL / 'failsafe-summary.log').read_text('utf-16'), JAR)
    sources = FINAL / 'source.sha256'
    require(digest(sources) == digest(ALL / 'source.sha256') ==
            '24faced60c5956cdf7c27a3131c3f37afb283f124c5527705d35beb87c466e24', 'B input list')
    lines = sources.read_text('utf-8-sig').splitlines()
    for line in lines:
        sha, name = line.split('  ', 1)
        require(digest(ROOT / name) == sha.lower(), name)
    print('B inputs', len(lines), 'JAR', SHA)
    jdk = ROOT / 'build/tools/jdk21.zip'
    sqlite = ROOT / 'build/tools/sqlite/sqlite3.exe'
    require(digest(jdk) == '206e1fff36e6651cf3317901f185b66e755b4a4cbac916260b3595444deb5452', jdk)
    require(digest(sqlite) == '12fcfacba589ec810d824688074c7b5065e0f117378fc5a50a3816a9dc158b18', sqlite)
    require(digest(OLD / 'old-six.db') == FIXTURES['updated.db'][1], 'previous G6')
    (KIT / 'fixtures').mkdir(parents=True)
    for source in (FINAL / JAR, FINAL / 'images.csv', sqlite):
        shutil.copyfile(source, KIT / source.name)
    with ZipFile(jdk) as z:
        z.extractall(KIT)
    for name, (source, sha, rounds) in FIXTURES.items():
        require(digest(source) == sha, name)
        target = KIT / 'fixtures' / name
        shutil.copyfile(source, target)
        con = sqlite3.connect(target.as_uri() + '?mode=ro&immutable=1', uri=True)
        try:
            for query, value in [('pragma user_version', 1), ('pragma integrity_check', 'ok'),
                                 ("select count(*) from sqlite_schema where type='table'", 8),
                                 ('select count(*) from rounds', rounds), ('select count(*) from cards', 48),
                                 ('select count(*) from round_results', rounds * 3),
                                 ('select count(*) from captured_cards', rounds * 48),
                                 ('select count(*) from round_yaku_results', rounds * 5)]:
                require(con.execute(query).fetchone()[0] == value, (name, query))
            require(not con.execute('pragma foreign_key_check').fetchall(), name)
        finally:
            con.close()
        require(sha == digest(target), name)
        print(name, rounds, sha)
    images = read_csv(KIT / 'images.csv')
    cards = read_csv(ROOT / 'hanafuda_cards.csv')
    require(len(images) == len(cards) == 48, 'image count')
    with ZipFile(KIT / JAR) as archive:
        for i, (image, card) in enumerate(zip(images, cards), 1):
            require(card['card_id'] == str(i) and image['png'] == f'{i:02}.png', i)
            entry = 'BOOT-INF/classes/static/img/' + card['image_path']
            require(image['jarEntry'] == entry and archive.namelist().count(entry) == 1, entry)
            data = archive.read(entry)
            require(hashlib.sha256(data).hexdigest() == image['sha256'] and len(data) == int(image['bytes']), entry)
            require(data == (ROOT / 'img' / card['image_path']).read_bytes(), entry)
            (KIT / 'cards').mkdir(exist_ok=True)
            (KIT / card['image_path']).write_bytes(data)
    print('images', len(images), sum(int(x['bytes']) for x in images))


def manifest():
    shutil.copyfile(SRC / 'field.ps1', KIT / 'field.ps1')
    files = sorted(p for p in KIT.rglob('*') if p.is_file() and p != KIT / 'files.csv')
    write_csv(KIT / 'files.csv', [['file', 'sha256']] + [[p.relative_to(KIT).as_posix(), digest(p)] for p in files])
    print('files', len(files))


def pack():
    path = C / 'step10-c-windows.zip'
    files = read_csv(KIT / 'files.csv')
    # Ship the blank kit only, even if someone left measurements alongside the templates.
    allowed = {JAR, 'sqlite3.exe', 'guide.html', 'book.html', 'credits.html', 'field.ps1', 'style.css', 'images.csv'}
    allowed.update('fixtures/' + name for name in FIXTURES)
    allowed.update(f'cards/{n:02}.png' for n in range(1, 49))
    allowed.update('forms/' + f + '.csv' for f in 'device runs cards pairs hand compare perf issues'.split())
    with ZipFile(ROOT / 'build/tools/jdk21.zip') as jdk:
        allowed.update(entry.filename for entry in jdk.infolist() if not entry.is_dir())
    require({r['file'] for r in files} == allowed and len(files) == len(allowed), 'unexpected kit contents')
    with ZipFile(path, 'x', ZIP_DEFLATED, compresslevel=3) as archive:
        for row in files + [dict(file='files.csv', sha256=digest(KIT / 'files.csv'))]:
            p = KIT / row['file']
            require(p.is_file() and digest(p) == row['sha256'], p)
            archive.write(p, p.relative_to(ROOT))
    with ZipFile(path) as archive:
        require(not archive.testzip(), 'ZIP CRC')
        require(len(archive.namelist()) == len(files) + 1, 'ZIP size')
    print(path.relative_to(ROOT), path.stat().st_size, digest(path))


def forms():
    conditions = read_csv(ROOT / 'phase2-step10-conditions.csv')
    cases = read_csv(ROOT / 'phase2-step10-cases.csv')
    runs = read_csv(ROOT / 'phase2-step10-runs.csv')
    design = (ROOT / 'phase2-test-cases.md').read_text('utf-8-sig').splitlines()
    manual = [r for r in runs if r['工程'] == 'C']
    ids = {r['ケースID'] for r in manual}
    require((len(conditions), len(cases), len(runs), len(manual), len(ids)) == (76, 207, 2716, 579, 61),
            'reconcile the current matrix before generating new sheets')
    require(len({r['サブ実行ID'] for r in runs}) == len(runs), 'duplicate sub-id')
    by_id = {c['ケースID']: c for c in cases}
    actions = []
    for r in manual:
        key = r['ケースID']
        c = by_id[key]
        line = design[int(c['期待値参照'].split('#L')[1]) - 1]
        case, given, steps, want = line[2:-2].split(' | ')
        require([case, given, steps, c['受け入れID']] == [key, c['前提・入力'], c['手順'], r['受け入れID']], key)
        require(r['判定'] == '未実施' and not r['実行ID'], 'a result exists: preserve it')
        sub = r['サブ実行ID']
        actions.append([sub, r['予定ブラウザ'], r['入力・組合せ・確認点'], c['観点'], r['担当層'],
                        c['C担当・代表操作'], given, steps, want, c['受け入れID'], key,
                        c['期待値参照'], c['証拠'] or 'Cで採取', 'evidence/' + sub])
    sheets = {}

    def sheet(code, title, intro, keys, data, fields):
        require(all(len(row) == len(keys) for row in data), code)
        sheets[code] = dict(title=title, intro=intro, keys=keys, rows=data, fields=fields)
        write_csv(KIT / 'forms' / (code + '.csv'),
                  [keys + fields] + [row + ['未実施' if f == '判定' else '' for f in fields] for row in data])

    (KIT / 'forms').mkdir(exist_ok=True)
    shared = ['実行ID', '日時・時差', '担当記号', '環境票ID', '実際のブラウザと版', 'PC・幅×高さ・DPR・実倍率']
    proof = ['証拠ファイル・関連明細', '判定', '未実施・不能の理由／差異・再現条件', '影響・不具合票・再試験ID']
    sheet('device', '端末と起動', '各PCで winver と実版を記録。差は省略せず、証拠はこのPCの results に保存。',
          ['PC', 'ブラウザ', '対象', '操作', '期待', '証拠先'],
          [[pc, browser, 'P2-C31～42・C47-09・C72', 'Check と winver、画面、空き、実版、通信、S00を確認',
            'Windows 11・NTFS・JDK 21・候補SHA一致・専用DBで利用準備完了', f'results/{pc}/']
           for pc in ('PC1', 'PC2') for browser in ('Chrome', 'Edge')],
          ['環境票ID','日時・時差','担当記号','winver 製品・版・ビルド','機種・CPU','RAM・SSD・空き・FS',
           '画面解像度・Hz・OS表示倍率','ブラウザ実版','Java・同梱依存／Maven使用有無','B候補との差と影響',
           'Checkログ・JAR SHA-256・画像一覧','専用home・DB・管理記録の絶対パス','初回／再開・起動コマンドとPID',
           '通信切断・空キャッシュ・待受・実際の接続先・外部要求数','OS再起動の前後時刻・通信状態','停止・両ロック・採取ログ'] + proof)
    sheet('runs', '共通表のC全579枠', '操作範囲は「C担当」。正本の手順にはBの自動試験も含む。障害注入、POST改変・再送は行わない。',
          ['サブ実行ID','対象ブラウザ','入力・確認点','観点','担当層','C担当','前提','正本の手順（各層共通）','期待結果',
           '受け入れID','ケースID','原文','Bの参照先','証拠先の例'], actions,
          shared + ['試験フォルダ・前提・fixtureとhash','実操作・対象・HTTP・遷移','画面・入力保持・DB・前後の差',
                    'DOM寸法・スクロール・フォーカス・処理中や失敗時の表示','時刻・所有・改訂・操作状態（分かる範囲）'] + proof)
    def subset(case):
        return [a for a in actions if a[10] == 'P2-C' + case]
    cards = read_csv(ROOT / 'hanafuda_cards.csv')
    sheet('cards', '実物札と48画像', '実物を月別に並べ、対応する札番号を確認。表示画面と実物の両方を記録。画像はクリックで原寸を開けます。',
          ['サブ実行ID','月','札ID','札名','種類','点','画像','操作','期待結果','証拠先の例'],
          [[a[0], c['month'], c['card_id'], c['name'], c['card_type'], c['points'], c['image_path'], a[2], a[8], a[-1]]
           for a, c in zip(subset('24-01'), cards)],
          ['実行ID・環境票・日時','実物セット記号と個体識別・絵柄','S02／S03','S04／S05','S11修正時','視認性・種類・点・月の差'] + proof)
    sheet('pairs', '同等候補13組', '5項目を各組で別々に確認。絵柄の差を記録し、実物を見ていない組は未実施。訂正の4分岐は共通表 C72-02。',
          ['サブ実行ID','組','月','画像1','画像2','操作','期待結果','証拠先の例'],
          [[a[0], a[2], cards[i-1]['month'], cards[i-1]['image_path'], cards[j-1]['image_path'], a[7], a[8], a[-1]]
           for a in subset('72-01') for i, j in [map(int, a[2].split()[-1].split('/'))]],
          ['実行ID・セット・観察者・日時','同月','同一絵柄で肉眼で区別不能','同種','同点','採用16役の成立と加算が同扱い',
           '根拠・識別点・役ごとの差','同等／別札／未確定','IDのみ／非同等／枚数差の訂正結果'] + proof)
    require(len(sheets['cards']['rows']) == 48 and len(sheets['pairs']['rows']) == 13, 'cards')
    roles = ['五光','四光','赤短','青短','七短','六短','表菅原','のみ','松桐坊主','猪鹿蝶','花見で一杯','月見で一杯','くさ','藤島','桐島','雨島']
    players = [[series, n, seat, 'ABC'[(n-1) % 3], case, f'evidence/{series}-{n:02d}']
               for series, case in [('REAL','P2-C33-01・34-01・35-01・36-01'), ('別12','P2-C33-02・17-02')]
               for n in range(1, 13) for seat in 'ABC']
    key = ['試合記号','回戦','枠','規定の親枠','ケースID','証拠先の例']
    details = ['札点','役点','回戦得点','枠累計','枠順位','個人担当回数','個人通算','個人平均','個人役履歴・成立数と加算数']
    sheet('hand', '入力前の手計算', 'REAL は選んだ予定回戦まで。別12 は別試合。3人分を手で計算して原票を固定。全役を不成立／加算／成立除外で区別し、空欄は未確認とする。',
          key, players, ['原票番号・試合番号対応','記録者・固定前の日時','実担当ID・固定名記号','親の実担当ID','札ID一覧（空は0枚）','枚数']
          + [str(m)+'月' for m in range(1,13)] + roles + details + ['48ID一意・月別0/2/4・札点264・得点0の検算','原記録の場所'])
    sheet('compare', '保存後の照合', '原票とS06～08・S10・S13、停止後のDBを各人別に照合。修正前後を別記し、期待値を変えない。',
          key, players, ['実行ID・時点・初回／修正後','原票番号・固定ファイル','試合ID・親と実担当ID','画面の札IDと月別枚数','画面の成立役・加算／除外'] +
          ['画面の'+d for d in details] + ['DBの担当・札ID・月別枚数','DBの成立役・加算／除外'] +
          ['DBからの'+d for d in details] + ['原票との差・再確認根拠・訂正前後・戻り先'] + proof)
    sheet('perf','長い役履歴の表示時間','Bからの申し送り P2-V04。各試行で条件を揃える。初回と再表示は別集計。手動参考値と規定の測定値を区別。',
          ['PC','ブラウザ','対象','操作','期待結果','証拠先の例'],
          [[pc, br, 'P2-C31-01／02・P2-V04・S13', step, '100試合・1200出場・3600役・固定名・リンク。通常遷移 p95≦2000ms', 'evidence/S13']
           for pc in ('PC1','PC2') for br in ('Chrome','Edge') for step in ('S01→登録番号1 初回','同一人 再表示')],
          ['実行ID・環境票・実版・表示条件','DBのhash・測定条件・方法'] + [f'{i}回目ms' for i in range(1,21)] +
          ['昇順19番目ms','最大ms','超過分析と再測定'] + proof)
    sheet('issues','差異・未実施・再測定','1件ずつIDを付け、最初の証拠も残す。データ消失・誤記録の疑いは当該試験を中止。',
          ['票番号','操作','期待結果','証拠先の例'], [[f'F{i:02d}','初回と再試験の比較','同条件での再現性と影響を区別', f'evidence/F{i:02d}'] for i in range(1,21)],
          ['ケースID・サブ実行ID','端末・実行ID・版・日時','前提・再現手順','期待','実測・差異・影響','中止と保全先','担当・原因・対策・再試験版','再確認の根拠と結果'] + proof)
    record = json.dumps(dict(jar=SHA, roles=roles, sheets=sheets), ensure_ascii=False, separators=(',', ':'))
    template = (SRC / 'book.html').read_text('utf-8')
    require(template.count('/*SHEETS*/null') == 1, 'book template')
    (KIT / 'book.html').write_text(template.replace('/*SHEETS*/null', record.replace('<',r'\u003c')), encoding='utf-8')
    for name in ('guide.html','style.css'):
        shutil.copyfile(SRC / name, KIT / name)
    with ZipFile(KIT / JAR) as archive:
        credit = archive.read('BOOT-INF/classes/static/card-credits.html').decode('utf-8')
        (KIT / 'credits.html').write_text(credit.replace('css/common.css','style.css'),encoding='utf-8')
    print('C cases', len(ids), 'sheets', {k:len(s['rows']) for k,s in sheets.items()})


if __name__ == '__main__':
    if sys.argv[1:] == ['pack']:
        pack()
    elif sys.argv[1:] == []:
        runtime()
        forms()
        manifest()
    else:
        raise SystemExit('python -B phase2-step10-c/prepare.py [pack]')
