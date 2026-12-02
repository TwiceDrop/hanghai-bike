# 杭海骑行 · 杭州公共自行车站点更新

主仓库 `TwiceDrop/hanghai-bike` 接收杭州市公共自行车站点上报，并向杭海骑行 App 分发审核过的覆盖数据。用户通过 App 长按地图可上报新增站，在杭州站点详情可上报纠错、搬迁或撤销。维护者在数据 PR 中审核和发布，一次可处理多个 Issue。

## 首次上线

主仓库已启用 Issues，站点 JSON 由 GitHub Pages 托管。在 **Settings → Pages** 选择 **Deploy from a branch**、**main** 和 **/docs**。部署后匿名访问下面的清单。初始清单应返回 HTTP 200、`latest_version = 0`、`deltas = []`，清单引用的 v0 快照应包含 `from_version = null`、`to_version = 0`、`changes = []`。在 App 点「立即检查更新」可核对连接。

```text
https://twicedrop.github.io/hanghai-bike/stations/e7af3ffb964ffaf1c3d08714230a27f272755e657019435b0de99ba98f4d3934/manifest.json
```

## 处理一条现场上报

在主仓库根目录执行以下命令，从最新 `main` 开审核分支。审核当前基线时直接用仓库内 App 的 `android/app/src/main/assets/stations.idx`。工具先验证原始文件的 SHA-256 与上报的基线，使用底表加当前版本覆盖构造有效站列表。基线登记表记录有效杭州旧站的 ID 区间。审核者从下列命令取得站名、站号和约 100 米内的候选，结合道路两侧、现场说明和已有 Issue 作判断。同名、同号可以跨越距离范围。

```sh
git fetch origin main
git switch -c review/issue-123 origin/main
gh issue view 123 -R TwiceDrop/hanghai-bike --json body --jq .body > /tmp/station-123.md
IDX=android/app/src/main/assets/stations.idx
python3 tools/stations/publish_stations.py inspect /tmp/station-123.md --stations-idx "$IDX"
```

确认现场信息和建议坐标可公开，再填写核对依据。审核记录会包含 Issue 编号、原始结构化上报、审核者、理由、发布时间以及最终分配的站 ID。如果正文有联系电话等无关资料，先请上报者编辑，再重新读取。重复或证据不足的上报可在 Issue 中注明结论并关闭。

```sh
python3 tools/stations/publish_stations.py publish --stations-idx "$IDX" \
  --report 123 /tmp/station-123.md --reviewer YOUR_GITHUB_LOGIN --reason "已核对站牌编号与路口位置"
python3 -m unittest discover -s tools/stations/tests -v
git fetch origin main
python3 tools/stations/publish_stations.py validate --against "$(git rev-parse origin/main)"
git add station-data/baselines station-data/reviews docs/stations
git commit -m "Review station report #123"
git push -u origin HEAD
gh pr create --base main --fill
```

一个版本可重复传入 `--report ISSUE_NUMBER BODY_FILE`，每个站在该版最多变更一次。旧版本上报若原站与当前信息一致，可以继续审核。原站已搬迁或撤销则需重新核对。若其他数据 PR 抢先发布同一版，在最新 `main` 重新运行审核发布命令。用后续版本纠正已发布的错误。

## 数据契约与验证

| 路径 | 用途 |
| --- | --- |
| `station-data/baselines/<base_id>.json` | 由与 SHA-256 匹配的 HST1 底表生成，记录初始化时间、有效杭州旧站 ID 区间。 |
| `station-data/reviews/<base_id>/vN.json` | 每版一份不可变审核记录，含各 Issue 的依据和确定的站 ID。 |
| `docs/stations/<base_id>/manifest.json` | 客户端读取的当前清单。含相对路径、字节数和小写 SHA-256。 |
| `docs/stations/<base_id>/deltas/vN.json` | 从 N−1 到 N 的不可变增量。 |
| `docs/stations/<base_id>/snapshots/vN.json` | 从基线重建的完整覆盖，包含撤销标记。v0 为空。 |

上报格式与 App 的 `StationReport.issueBody()` 一致，读取 Markdown 中唯一的 `json` 代码块，也接受单独的 JSON 对象。坐标固定为 WGS84 整数 E7，站号按字符串保留前导零。已有站沿用 `hz:<id>` 或既有社区 ID，新增站在发布时分配独立的 `hz:ugc:<UUIDv4>`。首次触及旧站时由审核端用匹配哈希的底表核对原站信息；公共 CI 能独立核对登记的 ID、后续覆盖及审核历史。

发布工具只写当前检出目录，最后替换当前清单。PR 合并后由 Pages 分发。Android 清单上限为 256 KiB，单包上限为 8 MiB，超限时工具会拒绝生成版本。每版都保留增量与累计快照，包括已撤销站的墓碑。

在仓库根目录执行以下命令即可复核当前数据与测试，无需底表或网络。

```sh
python3 -m unittest discover -s tools/stations/tests -v
python3 tools/stations/publish_stations.py validate
```

校验会从 v0 顺序重放各版审核记录，将预期的增量、累计快照和清单逐字节与分发目录对照，包括所有描述符中的大小与摘要。CI 另外用目标分支原有的工具对比可信的 Git 提交，阻止整套重算后改写旧审核、基线和版本文件。PR 工作流使用 `contents: read`，发布无需配置 Token、APK 签名材料或私有仓库访问凭据。GitHub 只在站点数据、发布工具或工作流改动时运行这个检查。

未来新增 App 基线时，在审核分支运行 `python3 tools/stations/publish_stations.py --base <新基线SHA256> init --stations-idx /path/to/stations.idx`，一个基线对应独立的 v0 和后续版本序列。
