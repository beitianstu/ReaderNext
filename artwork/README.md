# Reader Next 图标

原创矢量标志：纯色番茄顺时针倾斜45°，中间镂空书页；无渐变、阴影、文字或高光。
默认前景柔和陶土色 `#A8796D`、背景浅米色 `#F8EEE8`，顶部茎叶缩小28%，主体比例保持不变。重要轮廓位于自适应图标中央安全区，圆形/圆角方形由启动器决定。

- `reader-next-icon.svg`：带背景的矢量原稿。
- `reader-next-monochrome.svg`：透明背景的单色轮廓，可作为遮罩。
- `reader-next-icon-512.png`：原稿预览，正式 APK 使用矢量资源，不依赖这张位图。
- `app/src/main/res/drawable/ic_reader_next_foreground.xml`：与原稿相同的 VectorDrawable。
- `mipmap-anydpi-v26/ic_launcher.xml`：普通自适应图标。
- `mipmap-anydpi-v33/ic_launcher.xml`：增加 monochrome 层，复用纯色前景的 alpha，包括镂空区域。

Android 13+ 且启动器支持并开启「主题图标」时，系统根据壁纸/主题为单色层重新着色；不改 App 内用户选择的阅读背景。
依据：[Android 官方自适应图标说明](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive)。
