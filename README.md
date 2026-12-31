# 初墨的播放器

一个给自己做的 Android 音乐播放器，顺手也能听网易云和 B 站。Java + 传统 View，没上 Compose；minSdk 21 / targetSdk 34。

最初只是嫌系统播放器太笨：本地歌一多就乱，歌词对不上，切歌还顿一下。后来一点点加，到现在功能有点杂，但常用的东西都摆在明面上，没往三级菜单里藏。

说句彻底的：系统原生那个播放器就是一坨 s**t。扫描曲库跟开盲盒一样，刚拷进去的歌它能装死半天；歌单想排个序，点进去三层全是废话，f**k 半天都找不着入口；歌词永远对不上，还一副「我没错」的死人脸；切歌前必卡那么一下，纯粹是摆烂。它连「把歌放出来」这件事都做不利索，剩下的全指望用户自己哄着它。真搞不懂这种鬼东西是怎么预装进来的——这仓库就是一肚子气憋出来的，受够了，干脆自己写一个 (╬ Ò﹏Ó)

## 能做些什么

**听歌**
- 本地曲库 + 在线搜歌：网易云（eapi 不通自动切 xeapi）、B 站（WBI 签名，DASH 优先高码率，下载会校验长度、能续传）；QQ 音乐主要用来补歌词和翻译
- 列表循环 / 随机 / 单曲循环，倍速、A-B 复读、均衡器、ReplayGain、断点续播
- 切歌淡入，睡眠定时最后 30 秒慢慢收声再停；耳机或蓝牙断开自动暂停，摇一摇也能切歌
- 通知栏、锁屏、桌面小组件和悬浮歌词都在

**歌词**
- 本地 `.lrc` 和内嵌歌词永远优先，缺了再按设置里的顺序去网易云 / 酷狗 / QQ 找
- 逐字高亮（`<00:12.50>` 这种增强型 LRC）、翻译、±5 秒时间微调

**整理曲库**
- 扫描本地音乐、手动指定目录、屏蔽文件夹；歌名 / 歌手 / 专辑 / 路径实时搜，排序和首字母索引都有
- 改标签（MP3 用 USLT、FLAC 用 LYRICS）、联网补封面（同名 `.jpg`，每首只下一次）
- 删除歌曲会连带收掉同名歌词和封面，歌单、收藏、历史里一并清掉；误删了能从回收站捞回来
- 歌单新建 / 重命名 / 排序，多选批量加歌单、收藏、删除，JSON 导入导出；听歌统计跟着备份一起走
- M3U / M3U8 导入导出，SMB 和 WebDAV 远程串流（SMB 走本地 HTTP 代理，能边下边播、拖进度）

**其他**
- 深 / 浅 / AMOLED 纯黑，6 套主题色，首页标签自己排；播放页背景取封面主色，长标题会慢慢滚
- 有 Root 的话，设置里能手动把自己装进 `/system/framework` 变成系统应用
- 系统播不了的 APE / WMA 之类，可以切 FFmpeg 解码：先转成 FLAC 缓存再交给播放器
- 把一段文字交给系统 TTS 合成 WAV，当一首歌塞进队列（下面有接口说明）

## 把文字交给它朗读

`TextToAudioActivity` 是 exported 的，别的 App 不用权限就能把纯文本丢过来。

分享一段 `text/plain` 给「朗读文本」就行；Android 6.0+ 长按选中文字，菜单里也能找到它，只读不回写原文。

```java
Intent share = new Intent(Intent.ACTION_SEND);
share.setType("text/plain");
share.putExtra(Intent.EXTRA_TEXT, "今天天气不错，适合听一首歌。");
share.putExtra(Intent.EXTRA_SUBJECT, "天气播报");   // 可选，当曲目标题
startActivity(Intent.createChooser(share, "分享到"));
```

也可以直接调：

| 项 | 值 | 说明 |
|---|---|---|
| Action | `com.chumosplayer.action.SPEAK_TEXT` | 固定 |
| Extra | `com.chumosplayer.extra.TEXT` | `String`，必填 |
| Extra | `com.chumosplayer.extra.TITLE` | `String`，可选，默认取正文前 24 字 |
| Extra | `com.chumosplayer.extra.AUTO_PLAY` | `boolean`，默认 `false` |

```java
Intent i = new Intent("com.chumosplayer.action.SPEAK_TEXT");
i.putExtra("com.chumosplayer.extra.TEXT", "今天天气不错，适合听一首歌。");
i.putExtra("com.chumosplayer.extra.TITLE", "天气播报");
i.putExtra("com.chumosplayer.extra.AUTO_PLAY", true);
i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); // 从非 Activity Context 调用时加
startActivity(i);
```

命令行试一下：

```bash
adb shell am start -a com.chumosplayer.action.SPEAK_TEXT \
  --es com.chumosplayer.extra.TEXT "Hello Chumo" \
  --ez com.chumosplayer.extra.AUTO_PLAY true \
  -n com.chumosplayer/.TextToAudioActivity
```

默认 `AUTO_PLAY=false`，只把字填进输入框，等你点「生成并播放」；设为 `true` 才直接合成。只收纯文本，不接受外部路径，最多 4000 字；WAV 写应用私有目录，不用存储权限，卸载自动清掉。语音由系统 TTS 生成，不联网，所以设备得装好语音包（没中文包会退回默认语言）。

## 编译

```powershell
gradle assembleDebug assembleRelease
```

几个坑先说在前面：

- 用 **JDK 17**。AGP 8.1.4 在 JDK 22 上会报 `Unsupported class file major version 66`。
- 目录名带中文，`gradle.properties` 里开了 `android.overridePathCheck=true`。
- release 开了 R8 收缩，但 `app/proguard-rules.pro` 里写了 `-dontobfuscate`，只删无用代码、不改类名，出问题好查。
- `app/libs/` 下的 jar 和 `ffmpeg-kit-audio.aar` 是离线依赖，得跟着仓库一起提交。
- `release.jks` 和 `keystore.properties` 没进仓库，真要发版自己放一份到根目录。

## 致谢

功能清单参考过 [howshea/ArtisanMusic](https://github.com/howshea/ArtisanMusic)（GPL-3.0），代码是独立写的，没抄。用到了 androidx、Material、Gson、jaudiotagger、smbj、ffmpeg-kit。

---

要是这东西刚好合你胃口，右上角那颗小星星就拜托了，有人点一下真的会让人更愿意继续修 bug (´・ω・`)♡

Star 嘛……本来就是用来伸手要的，不是吗？ (⁄ ⁄•⁄ω⁄•⁄ ⁄) ｡ﾟ(ﾟ´ω`ﾟ)ﾟ｡

---

## 致敬

骂归骂，还是得谢谢把路先趟出来的人：

- [howshea/ArtisanMusic](https://github.com/howshea/ArtisanMusic)、[rRemix/APlayer](https://github.com/rRemix/APlayer) —— 功能清单和交互上借过不少主意，代码都是自己写的。
- [bilibili-plugins/bilibili-api-collect](https://github.com/bilibili-plugins/bilibili-api-collect)、[alpaca-herd/cria](https://github.com/alpaca-herd/cria) 以及 `@neteasecloudmusicapienhanced/api` —— 那些不肯好好给接口的地方，多亏有人一点点摸清楚了。
- 还有所有被难用的软件气到、却还是坐下来自己写了个替代品的人。

能安安静静听一首歌，这件事值得认真对待。 (｡•́︿•̀｡)ﾉ
