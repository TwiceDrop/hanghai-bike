# 杭海骑行

Android 8.0 及以上可离线浏览杭州、海宁，搜索地点，规划公共自行车行程。首次打开会从安装包解压地图和路网。应用负责路线规划，骑行导航由手机上安装的高德地图提供。

## 查地点、选起终点

首屏显示两市 7,946 个还车点（杭州 6,846、海宁 1,100），已排除数据中标记停用的 8 个站。数字表示该区域的站点数，点数字放大、点单站可查看名称或设为起终点。「全」返回全部站点视野。

点起点或终点，可输入中文片段、别名、地址、站号、全拼或拼音首字母，也可以选择「地图选点」。例如输入 `ling yin si`、`lys` 或 `灵隐伺` 可找到杭州的「灵隐寺」。同名地点可按杭州、海宁筛选。地图上未收录专名的位置仍可选取，使用邻近名称或显示经纬度。

2026-11-01 离线底图按杭州和海宁两市行政边界裁剪，含道路、水系、建筑、绿地和地名。地点索引有杭州 147,727 条、海宁 17,693 条，含公共自行车站。OSM 记录有专名时保留名称和可用别名。仅有类型的设施用类别和地址或坐标标示。覆盖程度取决于制图者已录入的数据。

店名未收录时，在选点框输入店名并点「去高德搜」。在高德的门店详情里分享给杭海骑行，也可直接粘贴分享链接。支持高德地点链接中的坐标及可解析的短链。若分享仅含地点编号且没有可读取的位置，可粘贴经纬度或地图点选。坐标支持高德（GCJ-02）和 GPS（WGS84）。导入的地点保存在本机，可再次按名称选用。仅解析高德分享短链时需要联网。

## 轨道预算与票价

首页的轨道票价选项从左到右横向平铺。最左为 0 元骑行，最右为起终点各自最近轨道站之间的全程普通票价。其间显示这段轨道行程沿途站对实际存在的金额，屏幕放不下时可左右滑动。点一个金额直接显示该票价的路线、乘车站数、全程用时以及相对 0 元方案的时间差。同一行程中切回已查看的票价会复用计算结果，更换起终点后从 0 元开始。路线卡上方用独立的蓝色底展示总用时、还车点与里程，下方逐段列出步行、骑行和乘车明细。全程耗时包含进出站与候车预留 7 分钟、每次轨道换乘预留 4 分钟、每次同站还车再借预留 2 分钟。时刻、列车班次和车桩余量均为非实时信息。通过同一车站站内换乘，杭州东的两个站区各自独立。

覆盖杭州地铁 1 至 10、16、19 号线和杭海城际，合计 270 个上下车站。普通成人单程票按站对查表，跨杭州地铁和杭海城际以临平南高铁站为界，两边票价相加。票价快照日期为 2026-11-06。临平南高铁站至许村 2 元、至海宁高铁西站 4 元、至浙大国际校区 9 元。票价不含自行车租用金额或乘客个人折扣。[分线路与全网站间票价工作簿](../rail-fares.xlsx)

杭州站间金额引自杭州地铁票价查询的 OpenMetro 快照，结合公开整理中三个异常站名的校正。杭海城际采用杭州日报开通报道所附运营方单程票价图的站间数值。线路及站点坐标使用 OSM 数据，结合运营时刻快照补齐缺少的停靠站。区间时间用公开静态数据，缺项按站间位置估算。[杭州地铁票价查询](https://www.hzmetro.com/) · [OpenMetro 杭州数据](https://github.com/Naptie/openmetro/tree/a25b71f8a1e815b3c37aaed82e5ad561a6544006/data/cn-hangzhou) · [杭州日报刊载的杭海票价表](https://apiv4.cst123.cn/cst/news/shareDetail?id=594189804262916096) · [站间金额与分段规则快照](https://github.com/BroBean1025/hangzhou-meetup/blob/5032082671fab3f42d1d252f26945f9befb6b872/docs/FARES.md)

## 骑行与步行

每段借车预计超过 55 分钟时，优先在约 48 分钟处找顺路且同一运营区域的还车点，检查进出站路径后，将还车和重新借车拆成两段高德导航。长途可连续换借多次。跨城原有换借也会重新开始计算。沿途没有合适站点时会提示超时风险。

从自由选定的起点沿步行路网寻找可达的借车点，还车后再步行到终点。跨运营区域时经南大街南还车、步行换借。路线卡显示每段距离和步行总量。例如默认行程中，约步行 145 米借车、175 米换骑、283 米到终点。站点到附近路网的接入距离为估算，当附近缺少站点时继续从两市未标记停用的站点中选取还车点。缺少可验证的路网连接时，相应分段标注直线距离，并保留选定站点与高德骑行入口。

首页点「规划并打开高德」后应用计算路线，直接打开高德的自行车路线页，带入第一段的借车点和还车点。可在高德内确认并开始骑行。跨城换借后，回到本应用，点第二段的「打开高德骑行」。步行段保留距离，全程步行时直接显示路线。如果未安装高德，安装后可在原行程中重试。

全览使用预先绘制的离线底图和分级聚合站点，街道矢量细节在放大后按需读取，首次算路时加载路网。应用不请求定位权限。地图交接传递本地 WGS84 站点并由高德进行坐标转换，并将 Intent 限定为高德地图安卓包。[高德路线规划接口](https://lbs.amap.com/api/amap-mobile/guide/android/route)

应用向 Android 请求当前分辨率下的高刷新率，包括兼容设备的 120 Hz 模式，实际刷新率由设备与系统设置决定。

## 数据

- 杭州缓存 6,846 个有效坐标点，来自 2026 年 11 月市数据开放平台。
- 海宁缓存 1,108 个有效坐标点，来自 2023 年 7 月公开快照。界面会标出已通过叮达样本核对的记录。
- 南大街南海宁侧使用 2023 年底表网点 `500000317`。仅把这处有两侧记录的换乘点加入路线计算，现场停放标线和通行动线仍待核验。
- 站点文件保留原始经纬度和坐标代码。底表未解释编号含义，当前用南大街南两侧的坐标差推断代码 1 为 BD-09、代码 2 为 GCJ-02，并估算对齐到路网。应用将接入路网的部分用虚线表示。其它代码的点保留原位置。
- 骑行道路考虑地图中已标出的自行车出入权限、单行和路面类型。步行路网独立处理步行道、台阶和步行通行限制。数据源覆盖的原始记录含历史站点。

站点来源为 [杭州市公共数据平台](https://data.hangzhou.gov.cn/dop/tpl/dataOpen/dataDetail.html?source_id=84327&source_type=DATA&source_type_str=A) 与 [浙江数据开放平台海宁目录](https://data.zjzwfw.gov.cn/dopServer/#/dataCatalogDetail?id=lrT40gzBxnRPYbUfRAa90g%3D%3D)。

地图与路网使用 [Geofabrik 2026-11-01 浙江切片](https://download.geofabrik.de/asia/china/zhejiang/zhejiang-261101.osm.pbf)。数据 © OpenStreetMap contributors，按 [ODbL 1.0](https://opendatacommons.org/licenses/odbl/1-0/) 提供。派生数据库位于 `app/src/main/assets/`，包括 `cities.sqlite.gz`、`network.bin.gz` 和 `streets.walkmap.gz`，按同一 ODbL 许可提供。[OpenStreetMap 版权](https://www.openstreetmap.org/copyright)

## 安装包签名

v0.2.0 起使用同一张 APK 签名证书。证书 SHA-256 为 `F9:AA:F8:58:8B:97:A4:93:2E:52:78:CC:37:F2:9F:1D:7D:00:0B:D9:A7:1A:DC:BD:D5:F6:F3:55:85:4B:EA:1E`。发布包与调试包都校验此证书。v0.1.0 交接包使用另一张证书。

在新机器上，把已有签名备份 `hanghai-bike.p12` 和单独保管的 `password.txt` 放进仅构建账户可读的目录。默认目录为 `$GRADLE_USER_HOME/hanghai-bike/signing`（常规安装为 `~/.gradle/hanghai-bike/signing`），也可通过环境变量 `HANGHAI_SIGNING_DIR` 指定。不要提交私钥或口令。可先运行 `./gradlew :app:verifyHanghaiSigner` 核对备份。缺少私钥或证书不符时，打包会停止。

## 构建

在此目录配置 JDK 17、Android SDK 36，运行以下命令。Windows 可使用 `gradlew.bat`。

```sh
./gradlew :app:assembleRelease
./gradlew :app:connectedDebugAndroidTest
```

正式 APK 输出到 `app/build/outputs/apk/release/app-release.apk`。第二条命令需要已连接的设备或模拟器，覆盖离线地点搜索、门到门行程、跨城骑行段、高德跳转参数和未安装处理。

## 重新生成离线数据

构建 APK 直接使用已打包的数据。更新数据时使用 Python 3.12，安装 `osmium`、`pypinyin` 、`shapely>=2` 和 `Pillow`。将 `CATALOG` 指向交接包内的 `outputs/叮达出行点位_20261122`，`PBF` 指向浙江省的 OSM PBF，在本目录执行以下命令。

```sh
assets=app/src/main/assets
python tools/build_offline_data.py --catalog "$CATALOG" --osm "$PBF" --out "$assets"
python tools/build_walking_data.py "$PBF" "$assets/streets.walkmap.gz"
python tools/build_city_map.py "$PBF" "$assets/stations.json" "$assets/cities.sqlite.gz"
python tools/build_overview.py "$assets/cities.sqlite.gz" app/src/main/res/drawable-nodpi
python tools/build_rail.py "$PBF" "$assets/rail.json"
```
