# License
GPL
# YGOMobile
Android编译环境
---------------------
    下载Android Studio和Android sdk
    
ndk编译环境(请用迅雷，旋风，或者翻墙vpn下载)
---------------------
    稳定ndk
    https://dl.google.com/android/repository/android-ndk-r29-windows.zip
    https://dl.google.com/android/repository/android-ndk-r29-darwin.dmg
    https://dl.google.com/android/repository/android-ndk-r29-linux.zip
    
重要
---------------------------------------------
    使用NDK R29编译已通过，其他NDK可能通不过，可选择以下其中一种方法配置NDK环境
    方式一（推荐）：直接使用Android Studio的SDK Manager安装NDK 29.0.14206865（不需要单独下载上面链接的包）

    方式二：根据自己的系统下载上面的压缩包，解压并且配置环境变量，cmd窗口，输ndk-build --version，看到一堆数字和英文的版权就是ok了
    不懂环境变量？没关系，自己自动把下文的ndk-build前面，加上NDK解压的文件夹比如D:\NDK\ndk-build -j4

1.准备数据
--------------------------
    从官网发布的apk提取，或者自己提供，scripts.zip里面是script文件夹
    （资源检查时原样拷到游戏目录 ygocore\scripts.zip，引擎直接按中央目录索引读取，不再解压落地）
    mobile\assets\data\cards.cdb
    mobile\assets\data\pics.zip
    mobile\assets\data\scripts.zip
    mobile\assets\data\fonts\ygo.ttf
    fonts获取：
    https://github.com/fallenstardust/YGOMobile-cn-ko-en/releases/download/sounds/ygo.ttf

    （windbot 已不再需要 libWindBot.aar，见下一节直接编译源码）

    构建时会自动把 mobile\assets\data\pics.zip、scripts.zip 重写为确定性 zip（条目按名称排序、
    时间戳统一 1980-01-01）且以 stored 形式打进 APK（androidResources.noCompress 'zip'），
    内容不变、只统一打包格式。这样增量补丁(ymp)能按 zip 内的成员级差分：只带变化/新增的卡图、
    脚本与中央目录，未变化的成员直接引用旧包；已规范化的文件会跳过，不重复写盘
    （手动执行：./gradlew :mobile:normalizeAssetZips）
    代价：APK 会比压缩存放大约 25MB（卡图包原字节 209MB vs 压缩后 193MB）

2.编译 ygo 与 windbot 的 so
-------------------------
    方式一（推荐）：使用 Gradle 任务 buildYgoCore
    项目根目录运行命令行窗口
    ./gradlew :libcore:buildYgoCore
    或在 Android Studio 右侧 Gradle 面板：libcore -> ygo -> buildYgoCore 双击执行
    清理产物：./gradlew :libcore:cleanYgoCore
    该任务自动使用 build.gradle 中 ndkVersion 指定的 NDK，无需配置系统环境变量
    同一次执行会先按 libcore/windbot/Makefile 编译 windbot 的 libwindbot.so，
    再执行 ndk-build 编译 libYGOMobile.so、libygoengine.so

    windbot 简要说明（已移除 libWindBot.aar 依赖）：
    - 源码：默认 ../windbot（与 YGOMobile 同级）；在 local.properties 写 windbot.dir=D:/windbot
      自定义（本机文件，不提交，路径用正斜杠），也可 -Pwindbot.dir=路径 临时覆盖；
      需要 .NET SDK 10；windbot 标准库保持零改动，Android 适配在 libcore/windbot/glue
    - 产物：mobile/libs/arm64-v8a、mobile/libs/x86_64 下的 libwindbot.so（卡表由 Java 快照推送，不随包 libsqlite3.so）
    - 单独编译：./gradlew :libcore:buildWindbotNative
    - 直接 make：make -f libcore/windbot/Makefile（需设置 ANDROID_NDK_HOME）
    
    方式二：命令行手动编译（仅引擎，不含 windbot）
    项目根目录运行命令行窗口
    cd libcore
    ndk-build -j4
    windbot 需在项目根目录另执行：make -f libcore/windbot/Makefile
    
    成功：libcore\libs\armeabi-v7a\libYGOMobile.so
    大于8M

3.包名和签名
---------------------
    一个手机相同包名的app只能同时存在一个，低版本无法覆盖高版本
    包名相同，签名不相同的app是无法覆盖安装。
    （因为你没有原版的签名，如果不想卸载原版，你需要改包名和准备自己的签名，不然你的app无法覆盖原版，或者无法同时存在）

4.如何改包名
----------------------------
    如果你需要改包名
    编辑：mobile\build.gradle
    applicationId "cn.garymb.ygomobile"
    cn.garymb.ygomobile改为你的包名，如果不懂，请在后面加.xxxx，例如我是菜菜，改为cn.garymb.ygomobile.caicai

5.修改PreferencesProvider
---------------------------
    Provider和包名类似也会冲突，如需与原版共存，也要修改
    将cn\garymb\ygomobile\ui\preference\YGOPreferencesProvider类改名
    然后把AndroidManifest.xml里provider一节也做对应修改
    
6.制作签名（仅第一次或者你没有签名文件）
--------------------------
    左边的project标签，选中mobile，点击顶部的菜单Build->Generate Signed Apk->Create New
    key store path: 点第一行的...选择保存位置或者手动输入，例如D:\ygo.jks
    Password:       签名密码，如果不懂，建议直接123456
    Alias:          签名key，随便一个名字，建议直接ygo
    Password:       key密码，如果不懂，建议直接123456
    First and Last name:随便一个名字

7.生成apk文件
-------------------------
    如果是自己电脑，最好勾上Remember passwords
    key store password  签名密码
    key alias           签名key
    key password        key密码
    点Next，第一行就是apk的保存文件夹，下面的V1和V2，如果不懂，请不要勾V2，然后点Finish。
