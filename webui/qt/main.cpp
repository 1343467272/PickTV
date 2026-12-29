// PickTV WebUI — 独立桌面窗口（Qt 6 Widgets + Qt WebEngine）
//
// 以独立应用的方式承载本机 PickTV WebUI（默认 http://localhost:8095）：
//  - Wayland app_id / X11 WM_CLASS 均为 picktv-webui，匹配 picktv-webui.desktop，
//    任务栏显示 PickTV 自己的图标，不再与浏览器合并；
//  - 菜单、确认框、文件选择/保存框全部走 Qt（KDE 下为 Breeze 风格）；
//  - 站外链接交给系统默认浏览器打开；站内 target="_blank" 链接（打开电视界面、
//    手机遥控器、新窗口打开）开一个新的独立窗口；
//  - 视频解码仍由 mpv 独立窗口（或浏览器解码模式）负责，本窗口只承载 WebUI。

#include <QApplication>
#include <QChildEvent>
#include <QCloseEvent>
#include <QCommandLineOption>
#include <QCommandLineParser>
#include <QDesktopServices>
#include <QDir>
#include <QEvent>
#include <QFileDialog>
#include <QFileInfo>
#include <QIcon>
#include <QInputDialog>
#include <QKeyEvent>
#include <QKeySequence>
#include <QLibraryInfo>
#include <QLineEdit>
#include <QLocalServer>
#include <QLocalSocket>
#include <QLocale>
#include <QMainWindow>
#include <QMessageBox>
#include <QPointer>
#include <QPushButton>
#include <QSettings>
#include <QShortcut>
#include <QStandardPaths>
#include <QStyle>
#include <QTimer>
#include <QTranslator>
#include <QUrl>
#include <QWebEngineDownloadRequest>
#include <QWebEngineFullScreenRequest>
#include <QWebEngineNewWindowRequest>
#include <QWebEnginePage>
#include <QWebEnginePermission>
#include <QWebEngineProfile>
#include <QWebEngineSettings>
#include <QWebEngineView>
#include <QWindow>
#include <QtWebEngineQuick/qtwebenginequickglobal.h>

#include <cstdio>
#include <functional>
#include <unistd.h>

namespace {

const QString kDefaultUrl = QStringLiteral("http://localhost:8095/");
const QString kAppTitle = QStringLiteral("PickTV");

QUrl originOf(const QUrl &url)
{
    QUrl origin = url;
    origin.setPath(QStringLiteral("/"));
    origin.setQuery(QString());
    origin.setFragment(QString());
    return origin;
}

QString buildNameFilter(const QStringList &mimes)
{
    QStringList patterns;
    bool any = false;
    for (const QString &raw : mimes) {
        const QString m = raw.trimmed().toLower();
        if (m == QLatin1String("*/*") || m == QLatin1String("*")) {
            return QStringLiteral("所有文件 (*)");
        }
        if (m == QLatin1String("application/json") || m.endsWith(QLatin1String("/json"))) {
            patterns << QStringLiteral("*.json");
            any = true;
        } else if (m.startsWith(QLatin1String("image/"))) {
            patterns << QStringLiteral("*.png") << QStringLiteral("*.jpg") << QStringLiteral("*.jpeg")
                     << QStringLiteral("*.webp") << QStringLiteral("*.gif") << QStringLiteral("*.bmp")
                     << QStringLiteral("*.svg");
            any = true;
        } else if (m.startsWith(QLatin1String("video/"))) {
            patterns << QStringLiteral("*.mp4") << QStringLiteral("*.mkv") << QStringLiteral("*.webm")
                     << QStringLiteral("*.mov") << QStringLiteral("*.avi") << QStringLiteral("*.flv")
                     << QStringLiteral("*.ts");
            any = true;
        } else if (m.startsWith(QLatin1String("audio/"))) {
            patterns << QStringLiteral("*.mp3") << QStringLiteral("*.flac") << QStringLiteral("*.aac")
                     << QStringLiteral("*.m4a") << QStringLiteral("*.wav") << QStringLiteral("*.ogg");
            any = true;
        } else if (m.startsWith(QLatin1String("text/"))) {
            patterns << QStringLiteral("*.txt") << QStringLiteral("*.md") << QStringLiteral("*.js")
                     << QStringLiteral("*.json") << QStringLiteral("*.srt") << QStringLiteral("*.ass")
                     << QStringLiteral("*.vtt");
            any = true;
        }
    }
    if (!any || patterns.isEmpty()) {
        return QStringLiteral("所有文件 (*)");
    }
    patterns.removeDuplicates();
    return QStringLiteral("支持的文件 (%1);;所有文件 (*)").arg(patterns.join(QLatin1Char(' ')));
}

class PickTvWindow;

QWebEngineProfile *g_profile = nullptr;
QPointer<PickTvWindow> g_primaryWindow;
QList<PickTvWindow *> g_windows;
QString g_smokeFlag;

PickTvWindow *createAppWindow(const QUrl &initialUrl, const QUrl &origin, QWebEngineProfile *profile,
                              bool primary, const QString &smokeFlag = QString());

class PickTvPage : public QWebEnginePage
{
public:
    PickTvPage(QWebEngineProfile *profile, QWidget *dialogParent, const QUrl &originUrl)
        : QWebEnginePage(profile, dialogParent)
        , m_dialogParent(dialogParent)
        , m_originUrl(originOf(originUrl))
    {
        // target="_blank"：站内链接（打开电视界面 / 手机遥控器 / 新窗口打开）新开一个
        // 独立窗口；站外链接交给系统默认浏览器。
        connect(this, &QWebEnginePage::newWindowRequested, this, [this](QWebEngineNewWindowRequest &request) {
            const QUrl url = request.requestedUrl();
            if (!url.isValid()) {
                return;
            }
            if (isLocalUrl(url)) {
                createAppWindow(url, m_originUrl, this->profile(), false, QString());
            } else {
                QDesktopServices::openUrl(url);
            }
        });
        // 站内页面（同源 localhost）按需授予媒体/剪贴板等权限，站外一律拒绝。
        connect(this, &QWebEnginePage::permissionRequested, this, [this](QWebEnginePermission permission) {
            if (!permission.isValid()) {
                return;
            }
            if (isLocalUrl(permission.origin())) {
                permission.grant();
            } else {
                permission.deny();
            }
        });
    }

    bool isLocalUrl(const QUrl &url) const
    {
        const QString scheme = url.scheme().toLower();
        if (scheme == QLatin1String("data") || scheme == QLatin1String("blob")
            || scheme == QLatin1String("about") || scheme == QLatin1String("javascript")) {
            return true;
        }
        if (scheme != QLatin1String("http")) {
            return false;
        }
        const QString host = url.host().toLower();
        if (host != QLatin1String("localhost") && host != QLatin1String("127.0.0.1")
            && host != QLatin1String("::1")) {
            return false;
        }
        return url.port(80) == m_originUrl.port(80);
    }

protected:
    bool acceptNavigationRequest(const QUrl &url, NavigationType type, bool isMainFrame) override
    {
        if (!isLocalUrl(url)) {
            if (url.isValid()) {
                QDesktopServices::openUrl(url);
            }
            return false;
        }
        return QWebEnginePage::acceptNavigationRequest(url, type, isMainFrame);
    }

    QStringList chooseFiles(FileSelectionMode mode, const QStringList &oldFiles,
                            const QStringList &acceptedMimeTypes) override
    {
        Q_UNUSED(oldFiles);
        const QString dir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation);
        const QString filter = buildNameFilter(acceptedMimeTypes);
        QWidget *parent = dialogParent();
        if (mode == FileSelectOpenMultiple || mode == FileSelectUploadFolder) {
            return QFileDialog::getOpenFileNames(parent, QStringLiteral("选择文件"), dir, filter);
        }
        const QString file = QFileDialog::getOpenFileName(parent, QStringLiteral("选择文件"), dir, filter);
        return file.isEmpty() ? QStringList() : QStringList{file};
    }

    void javaScriptAlert(const QUrl &securityOrigin, const QString &msg) override
    {
        Q_UNUSED(securityOrigin);
        QMessageBox box(QMessageBox::Information, kAppTitle, msg, QMessageBox::NoButton, dialogParent());
        QPushButton *ok = box.addButton(QStringLiteral("确定"), QMessageBox::AcceptRole);
        box.setDefaultButton(ok);
        box.exec();
    }

    bool javaScriptConfirm(const QUrl &securityOrigin, const QString &msg) override
    {
        Q_UNUSED(securityOrigin);
        QMessageBox box(QMessageBox::Question, kAppTitle, msg, QMessageBox::NoButton, dialogParent());
        QPushButton *ok = box.addButton(QStringLiteral("确定"), QMessageBox::AcceptRole);
        QPushButton *cancel = box.addButton(QStringLiteral("取消"), QMessageBox::RejectRole);
        box.setDefaultButton(ok);
        box.setEscapeButton(cancel);
        box.exec();
        return box.clickedButton() == ok;
    }

    bool javaScriptPrompt(const QUrl &securityOrigin, const QString &msg, const QString &defaultValue,
                          QString *result) override
    {
        Q_UNUSED(securityOrigin);
        bool ok = false;
        const QString text = QInputDialog::getText(dialogParent(), kAppTitle, msg,
                                                   QLineEdit::Normal, defaultValue, &ok);
        if (ok && result) {
            *result = text;
        }
        return ok;
    }

private:
    QWidget *dialogParent() const
    {
        if (QWebEngineView *v = QWebEngineView::forPage(const_cast<PickTvPage *>(this))) {
            return v->window();
        }
        return m_dialogParent;
    }

    QWidget *m_dialogParent = nullptr;
    QUrl m_originUrl;
};

class PickTvWindow : public QMainWindow
{
public:
    PickTvWindow(const QUrl &initialUrl, const QUrl &originUrl, QWebEngineProfile *profile,
                 const QString &smokeFlag, bool primary)
        : m_originUrl(originOf(originUrl))
        , m_smokeFlag(smokeFlag)
        , m_primary(primary)
    {
        setWindowTitle(kAppTitle);
        setMinimumSize(720, 520);
        setAttribute(Qt::WA_DeleteOnClose, true);
        g_windows.append(this);

        m_view = new QWebEngineView(this);
        m_page = new PickTvPage(profile, this, m_originUrl);
        m_view->setPage(m_page);
        setCentralWidget(m_view);

        QWebEngineSettings *s = m_view->settings();
        s->setAttribute(QWebEngineSettings::JavascriptEnabled, true);
        s->setAttribute(QWebEngineSettings::JavascriptCanAccessClipboard, true);
        s->setAttribute(QWebEngineSettings::JavascriptCanOpenWindows, false);
        s->setAttribute(QWebEngineSettings::LocalStorageEnabled, true);
        s->setAttribute(QWebEngineSettings::FullScreenSupportEnabled, true);
        s->setAttribute(QWebEngineSettings::PlaybackRequiresUserGesture, false);
        s->setAttribute(QWebEngineSettings::FocusOnNavigationEnabled, true);
        // 平滑滚动：Qt WebEngine 默认关闭滚轮/键盘的滚动动画，开启后与浏览器观感一致。
        s->setAttribute(QWebEngineSettings::ScrollAnimatorEnabled, true);

        m_page->setBackgroundColor(palette().color(QPalette::Window));

        connect(m_view, &QWebEngineView::titleChanged, this, [this](const QString &title) {
            setWindowTitle(title.trimmed().isEmpty() ? kAppTitle : title);
        });
        connect(m_page, &QWebEnginePage::fullScreenRequested, this,
                [](QWebEngineFullScreenRequest request) { request.accept(); });
        connect(m_view, &QWebEngineView::loadFinished, this, [this](bool ok) {
            if (ok) {
                logGpuStatus();
                if (!m_smokeFlag.isEmpty()) {
                    runSmoke();
                }
            } else if (!m_smokeFlag.isEmpty()) {
                std::fprintf(stderr, "SMOKE: load failed\n");
                QTimer::singleShot(50, qApp, &QCoreApplication::quit);
            }
        });

        installShortcuts();
        if (m_primary) {
            restoreWindowState();
        } else {
            resize(1280, 860);
        }

        m_view->setUrl(initialUrl);
    }

    void bringToFront()
    {
        if (isMinimized()) {
            showNormal();
        }
        if (!isVisible()) {
            show();
        }
        raise();
        activateWindow();
        if (QWindow *handle = windowHandle()) {
            handle->requestActivate();
        }
    }

    bool isPrimary() const { return m_primary; }

protected:
    bool eventFilter(QObject *watched, QEvent *event) override
    {
        // 全屏时按 Esc 退出窗口全屏；非全屏时 Esc 留给页面（TV 模式用 Esc 返回/关闭弹窗）。
        if (event->type() == QEvent::KeyPress && isFullScreen()) {
            auto *keyEvent = static_cast<QKeyEvent *>(event);
            if (keyEvent->key() == Qt::Key_Escape) {
                showNormal();
                return true;
            }
        }
        return QMainWindow::eventFilter(watched, event);
    }

    void closeEvent(QCloseEvent *event) override
    {
        g_windows.removeAll(this);
        if (m_primary) {
            QSettings settings;
            settings.setValue(QStringLiteral("window/geometry"), saveGeometry());
            settings.setValue(QStringLiteral("window/maximized"), isMaximized());
            settings.sync();
        }
        QMainWindow::closeEvent(event);
    }

private:
    void logGpuStatus()
    {
        const QString js = QStringLiteral(
            "(function(){try{"
            "var c=document.createElement('canvas');"
            "var gl=c.getContext('webgl')||c.getContext('experimental-webgl');"
            "if(!gl)return 'unavailable';"
            "var d=gl.getExtension('WEBGL_debug_renderer_info');"
            "return d?gl.getParameter(d.UNMASKED_RENDERER_WEBGL):gl.getParameter(gl.RENDERER);"
            "}catch(e){return 'error:'+e}})()");
        m_page->runJavaScript(js, [](const QVariant &value) {
            const QString renderer = value.toString().trimmed().isEmpty()
                                         ? QStringLiteral("unknown")
                                         : value.toString().trimmed();
            const QString lower = renderer.toLower();
            const bool software = lower == QLatin1String("unavailable")
                                  || lower.startsWith(QLatin1String("error:"))
                                  || lower.contains(QLatin1String("swiftshader"))
                                  || lower.contains(QLatin1String("llvmpipe"))
                                  || lower.contains(QLatin1String("softpipe"))
                                  || lower.contains(QLatin1String("software"));
            std::fprintf(stderr, "[webview] GPU 渲染器：%s\n", renderer.toUtf8().constData());
            std::fprintf(stderr, "[webview] GPU 加速：%s\n",
                         software ? "未启用（软件渲染）" : "已启用（硬件加速）");
            std::fflush(stderr);
        });
    }

    void runSmoke()
    {
        QTimer::singleShot(700, this, [this]() {
            const QString js = QStringLiteral(
                "JSON.stringify({"
                "title: document.title,"
                "ready: document.readyState,"
                "href: location.href,"
                "links: document.links.length,"
                "buttons: document.querySelectorAll('button').length,"
                "text: (document.body.innerText || '').slice(0, 80)"
                "})");
            m_page->runJavaScript(js, [this](const QVariant &value) {
                std::fprintf(stderr, "SMOKE: %s style=%s desktop=%s platform=%s\n",
                             value.toString().toUtf8().constData(),
                             qApp->style()->objectName().toUtf8().constData(),
                             QGuiApplication::desktopFileName().toUtf8().constData(),
                             QGuiApplication::platformName().toUtf8().constData());
                std::fflush(stderr);
                qApp->quit();
            });
        });
    }

    void restoreWindowState()
    {
        QSettings settings;
        const QByteArray geometry = settings.value(QStringLiteral("window/geometry")).toByteArray();
        if (geometry.isEmpty()) {
            resize(1440, 900);
        } else {
            restoreGeometry(geometry);
        }
    }

    void installShortcuts()
    {
        auto add = [this](const QKeySequence &seq, const std::function<void()> &fn) {
            auto *shortcut = new QShortcut(seq, this);
            shortcut->setContext(Qt::WindowShortcut);
            connect(shortcut, &QShortcut::activated, this, fn);
        };
        add(QKeySequence(Qt::Key_F5), [this]() { m_view->reload(); });
        add(QKeySequence(QStringLiteral("Ctrl+R")), [this]() { m_view->reload(); });
        add(QKeySequence(QStringLiteral("Ctrl+Shift+R")),
            [this]() { m_page->triggerAction(QWebEnginePage::ReloadAndBypassCache); });
        add(QKeySequence(Qt::Key_F11), [this]() {
            if (isFullScreen()) {
                showNormal();
            } else {
                showFullScreen();
            }
        });
        // Esc 退出全屏要优先于页面按键处理（TV 模式页面自己也用 Esc 返回）。
        qApp->installEventFilter(this);
    }

    QUrl m_originUrl;
    QString m_smokeFlag;
    bool m_primary = true;
    QWebEngineView *m_view = nullptr;
    PickTvPage *m_page = nullptr;
};

PickTvWindow *createAppWindow(const QUrl &initialUrl, const QUrl &origin, QWebEngineProfile *profile,
                              bool primary, const QString &smokeFlag)
{
    auto *window = new PickTvWindow(initialUrl, origin, profile, smokeFlag, primary);
    window->show();
    window->bringToFront();
    return window;
}

QIcon loadAppIcon()
{
    QIcon icon = QIcon::fromTheme(QStringLiteral("picktv-webui"));
    if (!icon.isNull()) {
        return icon;
    }
    const QString appDir = QCoreApplication::applicationDirPath();
    const QStringList candidates = {
        appDir + QStringLiteral("/picktv-webui.svg"),
        appDir + QStringLiteral("/../public/icon.svg"),
        appDir + QStringLiteral("/../../packaging/arch/picktv-webui.svg"),
        appDir + QStringLiteral("/../packaging/arch/picktv-webui.svg"),
        QStringLiteral("/usr/share/icons/hicolor/scalable/apps/picktv-webui.svg"),
    };
    for (const QString &path : candidates) {
        if (QFileInfo::exists(path)) {
            QIcon candidate(path);
            if (!candidate.isNull()) {
                return candidate;
            }
        }
    }
    return QIcon();
}

QString localServerName()
{
    return QStringLiteral("picktv-webui-app-%1").arg(static_cast<qulonglong>(::getuid()));
}

void handleDownload(QWebEngineDownloadRequest *download)
{
    if (!download) {
        return;
    }
    QString suggested = download->downloadFileName();
    if (suggested.isEmpty()) {
        suggested = QStringLiteral("picktv-download");
    }
    QString dir = download->downloadDirectory();
    if (dir.isEmpty()) {
        dir = QStandardPaths::writableLocation(QStandardPaths::DownloadLocation);
    }
    const QString startPath = QDir(dir).filePath(suggested);
    const QString path = QFileDialog::getSaveFileName(QApplication::activeWindow(),
                                                      QStringLiteral("保存文件"), startPath);
    if (path.isEmpty()) {
        download->cancel();
        return;
    }
    QFileInfo info(path);
    if (info.exists()) {
        QFile::remove(info.absoluteFilePath());
    }
    download->setDownloadDirectory(info.absolutePath());
    download->setDownloadFileName(info.fileName());
    download->accept();
}

} // namespace


// Qt WebEngine（内部 QQuickWidget + Chromium）在 KDE Wayland 下走 Qt 原生 "wayland"
// 输入法上下文时，QWaylandTextInputV2 不会为 WebEngine 启用文本输入，fcitx5 收不到
// 输入焦点，表现为无法输入中文（只能输入英文）。这里仅对本进程改用 fcitx/ibus 的
// Qt 平台输入法模块（fcitx5-qt 的 D-Bus 输入上下文，已实测能在页面内输入中文），
// 不修改系统全局的 QT_IM_MODULE=wayland 配置；用户已显式指定非 wayland 模块时不干预。
static void preferWebEngineInputMethodModule()
{
#ifdef Q_OS_LINUX
    const QByteArray current = qgetenv("QT_IM_MODULE").trimmed().toLower();
    if (!current.isEmpty() && current != "wayland") {
        return;
    }
    const QByteArray qpa = qgetenv("QT_QPA_PLATFORM").trimmed().toLower();
    if (qpa.startsWith("xcb") || qpa.startsWith("offscreen") || qpa.startsWith("minimal")
        || qpa.startsWith("vnc") || qpa.startsWith("eglfs") || qpa.startsWith("linuxfb")) {
        return;
    }
    if (!qpa.startsWith("wayland") && qEnvironmentVariableIsEmpty("WAYLAND_DISPLAY")) {
        return;
    }
    const QByteArray hints = (qgetenv("XMODIFIERS") + ' ' + qgetenv("GTK_IM_MODULE") + ' '
                              + qgetenv("INPUT_METHOD") + ' ' + qgetenv("QT_IM_MODULES")).toLower();
    QStringList candidates;
    if (hints.contains("fcitx")) {
        candidates << QStringLiteral("fcitx");
    }
    if (hints.contains("ibus")) {
        candidates << QStringLiteral("ibus");
    }
    const QString pluginDir = QLibraryInfo::path(QLibraryInfo::PluginsPath)
                              + QStringLiteral("/platforminputcontexts");
    for (const QString &candidate : candidates) {
        const QString pattern = QStringLiteral("lib%1*platforminputcontextplugin.so").arg(candidate);
        if (!QDir(pluginDir).entryList(QStringList{pattern}, QDir::Files).isEmpty()) {
            qputenv("QT_IM_MODULE", candidate.toUtf8());
            std::fprintf(stderr, "[ime] QT_IM_MODULE: %s -> %s（Qt WebEngine 中文输入兼容）\n",
                         current.isEmpty() ? "(unset)" : current.constData(),
                         candidate.toUtf8().constData());
            std::fflush(stderr);
            return;
        }
    }
#endif
}

int main(int argc, char *argv[])
{
    preferWebEngineInputMethodModule();

    // 确保 Chromium 侧的平滑滚动开关打开，同时保留用户已有的自定义参数。
    {
        QByteArray flags = qgetenv("QTWEBENGINE_CHROMIUM_FLAGS").trimmed();
        if (!flags.contains("smooth-scrolling")) {
            if (!flags.isEmpty()) {
                flags.append(' ');
            }
            flags.append("--enable-smooth-scrolling");
            qputenv("QTWEBENGINE_CHROMIUM_FLAGS", flags);
        }
    }

    QtWebEngineQuick::initialize();

    QApplication app(argc, argv);
    QCoreApplication::setOrganizationName(QStringLiteral("picktv-webui"));
    QCoreApplication::setApplicationName(QStringLiteral("picktv-webui"));
    QGuiApplication::setDesktopFileName(QStringLiteral("picktv-webui"));
    QApplication::setWindowIcon(loadAppIcon());
    g_smokeFlag = qEnvironmentVariable("PICKTV_APP_SMOKE");

    // Qt 自带对话框/按钮的中文翻译（qtbase_zh_CN.qm）。
    QTranslator qtTranslator;
    if (qtTranslator.load(QLocale(), QStringLiteral("qtbase"), QStringLiteral("_"),
                          QLibraryInfo::path(QLibraryInfo::TranslationsPath))) {
        app.installTranslator(&qtTranslator);
    }
    QTranslator webEngineTranslator;
    if (webEngineTranslator.load(QLocale(), QStringLiteral("qtwebengine"), QStringLiteral("_"),
                                 QLibraryInfo::path(QLibraryInfo::TranslationsPath))) {
        app.installTranslator(&webEngineTranslator);
    }

    QCommandLineParser parser;
    parser.setApplicationDescription(QStringLiteral("PickTV WebUI 独立窗口"));
    parser.addHelpOption();
    QCommandLineOption urlOption(QStringList{QStringLiteral("u"), QStringLiteral("url")},
                                 QStringLiteral("PickTV WebUI 页面地址"), QStringLiteral("url"), kDefaultUrl);
    parser.addOption(urlOption);
    parser.process(app);

    QUrl pageUrl(parser.value(urlOption));
    if (!pageUrl.isValid() || pageUrl.scheme().isEmpty()) {
        pageUrl = QUrl(kDefaultUrl);
    }
    const QUrl originUrl = originOf(pageUrl);

    // 已有窗口在运行时，通知它前置并退出（单实例）。
    const QString serverName = localServerName();
    {
        QLocalSocket probe;
        probe.connectToServer(serverName);
        if (probe.waitForConnected(250) && probe.state() == QLocalSocket::ConnectedState) {
            probe.write("activate\n");
            probe.flush();
            probe.waitForBytesWritten(250);
            probe.disconnectFromServer();
            return 0;
        }
    }

    // 数据目录：localStorage 等放在 PickTV 数据目录下的 webview 子目录，与浏览器模式分开保存。
    const QString dataDir = QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation)
                            + QStringLiteral("/picktv-webui/webview");
    const QString cacheDir = QStandardPaths::writableLocation(QStandardPaths::GenericCacheLocation)
                             + QStringLiteral("/picktv-webui/webview");
    QDir().mkpath(dataDir);
    QDir().mkpath(cacheDir);

    auto *profile = new QWebEngineProfile(QStringLiteral("picktv-webui"), &app);
    profile->setPersistentStoragePath(dataDir);
    profile->setCachePath(cacheDir);
    profile->setHttpCacheType(QWebEngineProfile::DiskHttpCache);
    QObject::connect(profile, &QWebEngineProfile::downloadRequested, &app, &handleDownload);
    g_profile = profile;

    auto *window = createAppWindow(pageUrl, originUrl, profile, true, g_smokeFlag);
    g_primaryWindow = window;

    QLocalServer server;
    QLocalServer::removeServer(serverName);
    if (server.listen(serverName)) {
        QObject::connect(&server, &QLocalServer::newConnection, &app, [&server]() {
            while (QLocalSocket *socket = server.nextPendingConnection()) {
                QObject::connect(socket, &QLocalSocket::disconnected, socket, &QObject::deleteLater);
                auto handleData = [socket]() {
                    const QByteArray data = socket->readAll();
                    if (data.contains("activate")) {
                        // 优先前置主窗口；主窗口已关闭时前置任意仍打开的窗口。
                        if (g_primaryWindow) {
                            g_primaryWindow->bringToFront();
                        } else if (!g_windows.isEmpty()) {
                            g_windows.last()->bringToFront();
                        }
                    }
                };
                QObject::connect(socket, &QLocalSocket::readyRead, socket, handleData);
                if (socket->bytesAvailable() > 0) {
                    handleData();
                }
            }
        });
    }

    // 主窗口恢复上次尺寸/最大化；show 已由 createAppWindow 调用，这里仅处理最大化状态。
    QSettings settings;
    if (settings.value(QStringLiteral("window/maximized"), false).toBool()) {
        window->showMaximized();
    }
    window->bringToFront();

    return app.exec();
}
