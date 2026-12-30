/* 统一应用壳：模块注册、路由、图标轨、主题/语言/帮助入口 */
(function () {
    var STATIC_BASE = window.STATIC_BASE || '/command/static/file';
    var STORAGE_LAST_MODULE = 'appLastModule';

    var modules = [];
    var frames = {};
    var currentView = null;
    var currentModule = null;
    var lastModuleBeforeHelp = null;
    var helpFrame = null;
    var helpLoadedLang = null;
    var initializing = false;

    window.registerAppModule = function (def) {
        if (!def || !def.id) return;
        var existing = modules.find(function (m) { return m.id === def.id; });
        if (existing) {
            Object.assign(existing, def);
        } else {
            modules.push(def);
        }
    };

    // 核心模块：base / main 均存在
    window.registerAppModule({ id: 'files', titleKey: 'fm.page_title', icon: 'bi-folder2-open', url: 'files.html', order: 10 });
    window.registerAppModule({ id: 'chat', titleKey: 'fm.ai_chat', icon: 'bi-chat-dots-fill', url: 'openwebui/chat.html', order: 20 });
    window.registerAppModule({ id: 'users', titleKey: 'fm.user_management', icon: 'bi-people', url: 'user.html', adminOnly: true, order: 50 });

    function isEmbeddedRouteAdmin() {
        return !!(window.currentUserData && window.currentUserData.role === 'admin');
    }

    function getModule(id) {
        return modules.find(function (m) { return m.id === id; });
    }

    function visibleModules() {
        var admin = isEmbeddedRouteAdmin();
        return modules.filter(function (m) {
            return !m.adminOnly || admin;
        }).sort(function (a, b) {
            return (a.order || 100) - (b.order || 100);
        });
    }

    async function loadFeatureModules() {
        // main 分支专属模块入口：文件不存在时静默忽略，base 分支无需改动壳代码
        try {
            var res = await fetch(STATIC_BASE + '/common/app-features.js?t=' + Date.now(), { cache: 'no-store' });
            if (!res.ok) return;
            var ct = res.headers.get('content-type') || '';
            if (ct.indexOf('javascript') === -1 && ct.indexOf('ecmascript') === -1) return;
            var code = await res.text();
            var script = document.createElement('script');
            script.textContent = code;
            document.head.appendChild(script);
        } catch (e) {
            // 可选功能入口缺失不影响核心壳
        }
    }

    function renderRail() {
        var container = document.getElementById('railModules');
        if (!container) return;
        container.innerHTML = visibleModules().map(function (m) {
            var label = window.t ? t(m.titleKey) : m.titleKey;
            var active = currentView === m.id ? ' active' : '';
            return '<div class="rail-btn-wrap">' +
                '<button class="rail-btn rail-module-btn' + active + '" data-module="' + m.id + '" aria-label="' + escapeAttr(label) + '">' +
                '<i class="bi ' + m.icon + '"></i><span class="rail-tip">' + escapeAttr(label) + '</span>' +
                '</button></div>';
        }).join('');

        container.querySelectorAll('[data-module]').forEach(function (btn) {
            btn.addEventListener('click', function () {
                var id = btn.getAttribute('data-module');
                if (currentView === id) return;
                applyRoute(id, null, true);
            });
        });
        updateRailActive();
    }

    function updateRailActive() {
        document.querySelectorAll('.rail-module-btn').forEach(function (btn) {
            btn.classList.toggle('active', btn.getAttribute('data-module') === currentView);
        });
        var helpBtn = document.getElementById('railHelpBtn');
        if (helpBtn) helpBtn.classList.toggle('active', currentView === 'help');
    }

    function updateAvatar() {
        var avatar = document.getElementById('railAvatar');
        var userBtn = document.getElementById('railUserBtn');
        if (!avatar || !userBtn) return;
        var data = window.currentUserData || window.currentUser;
        var name = data ? (data.nickname || data.username || '') : '';
        avatar.textContent = name ? name.charAt(0).toUpperCase() : 'U';
        var tip = userBtn.querySelector('.rail-tip');
        if (tip) tip.textContent = name || (getLang() === 'zh' ? '用户信息' : 'User Profile');
        userBtn.setAttribute('aria-label', name || 'User Profile');
    }

    function renderPopovers() {
        var langPopover = document.getElementById('langPopover');
        if (langPopover) {
            langPopover.innerHTML = '<div class="rail-popover-title">' + escapeAttr(getLang() === 'zh' ? '语言' : 'Language') + '</div>' +
                '<div class="lang-option" data-lang="zh"><span class="lang-dot zh"></span><span>中文</span></div>' +
                '<div class="lang-option" data-lang="en"><span class="lang-dot en"></span><span>English</span></div>';
        }
        var themePopover = document.getElementById('themePopover');
        if (themePopover) {
            var themes = [
                { id: 'light', key: 'theme.light' },
                { id: 'dark', key: 'theme.dark' },
                { id: 'ocean', key: 'theme.ocean' },
                { id: 'sunset', key: 'theme.sunset' },
                { id: 'forest', key: 'theme.forest' }
            ];
            themePopover.innerHTML = '<div class="rail-popover-title">' + escapeAttr(t('theme.switch')) + '</div>' +
                themes.map(function (th) {
                    return '<div class="theme-option" data-theme="' + th.id + '"><span class="theme-dot ' + th.id + '"></span><span>' + escapeAttr(t(th.key)) + '</span></div>';
                }).join('');
        }
        updateLangUI();
        updateThemeUI();
        var helpBtn = document.getElementById('railHelpBtn');
        if (helpBtn) helpBtn.setAttribute('aria-label', t('login.help_text'));
        var logoutBtn = document.getElementById('railLogoutBtn');
        if (logoutBtn) logoutBtn.setAttribute('aria-label', t('user.logout'));
        var themeBtn = document.getElementById('railThemeBtn');
        if (themeBtn) themeBtn.setAttribute('aria-label', t('theme.switch'));
    }

    function updateLangUI() {
        var lang = getLang();
        var label = lang === 'zh' ? '中文' : 'English';
        var tip = document.querySelector('#railLangBtn .rail-tip');
        if (tip) tip.textContent = label;
        var btn = document.getElementById('railLangBtn');
        if (btn) btn.setAttribute('aria-label', lang === 'zh' ? '语言' : 'Language');
        document.querySelectorAll('#langPopover .lang-option').forEach(function (opt) {
            opt.classList.toggle('active', opt.getAttribute('data-lang') === lang);
        });
    }

    function updateThemeUI() {
        var theme = localStorage.getItem('fileManagerTheme') || 'light';
        document.querySelectorAll('#themePopover .theme-option').forEach(function (opt) {
            opt.classList.toggle('active', opt.getAttribute('data-theme') === theme);
        });
        var tip = document.querySelector('#railThemeBtn .rail-tip');
        if (tip) tip.textContent = t('theme.switch');
    }

    function closePopovers() {
        document.querySelectorAll('.rail-popover.open').forEach(function (el) {
            el.classList.remove('open');
        });
    }

    function togglePopover(id) {
        var pop = document.getElementById(id);
        if (!pop) return;
        var willOpen = !pop.classList.contains('open');
        closePopovers();
        if (willOpen) pop.classList.add('open');
    }

    function broadcastTheme(theme) {
        document.querySelectorAll('.module-frame').forEach(function (frame) {
            try {
                if (frame.contentWindow) {
                    frame.contentWindow.postMessage({ type: 'app-theme', theme: theme }, window.location.origin);
                }
            } catch (e) {}
        });
    }

    function applyTheme(theme) {
        if (typeof window.setTheme === 'function') {
            window.setTheme(theme);
        } else {
            localStorage.setItem('fileManagerTheme', theme);
        }
        updateThemeUI();
        broadcastTheme(theme);
    }

    function bindBottomIcons() {
        var langBtn = document.getElementById('railLangBtn');
        if (langBtn) {
            langBtn.addEventListener('click', function (e) {
                e.stopPropagation();
                togglePopover('langPopover');
            });
        }
        var themeBtn = document.getElementById('railThemeBtn');
        if (themeBtn) {
            themeBtn.addEventListener('click', function (e) {
                e.stopPropagation();
                togglePopover('themePopover');
            });
        }
        var langPopover = document.getElementById('langPopover');
        if (langPopover) {
            langPopover.addEventListener('click', function (e) {
                var opt = e.target.closest('.lang-option');
                if (!opt) return;
                var lang = opt.getAttribute('data-lang');
                closePopovers();
                if (typeof window.selectLang === 'function') {
                    window.selectLang(lang);
                } else if (typeof window.setLang === 'function') {
                    window.setLang(lang);
                }
            });
        }
        var themePopover = document.getElementById('themePopover');
        if (themePopover) {
            themePopover.addEventListener('click', function (e) {
                var opt = e.target.closest('.theme-option');
                if (!opt) return;
                var theme = opt.getAttribute('data-theme');
                applyTheme(theme);
                closePopovers();
            });
        }
        var helpBtn = document.getElementById('railHelpBtn');
        if (helpBtn) {
            helpBtn.addEventListener('click', function () {
                closePopovers();
                if (currentView !== 'help') {
                    lastModuleBeforeHelp = currentModule;
                    applyRoute('help', null, true);
                }
            });
        }
        var userBtn = document.getElementById('railUserBtn');
        if (userBtn) {
            userBtn.addEventListener('click', function () {
                closePopovers();
                openUserSettings();
            });
        }
        var logoutBtn = document.getElementById('railLogoutBtn');
        if (logoutBtn) {
            logoutBtn.addEventListener('click', function () {
                closePopovers();
                if (typeof window.logout === 'function') window.logout();
            });
        }
        document.addEventListener('click', function (e) {
            if (!e.target.closest('.rail-btn-wrap') && !e.target.closest('.rail-popover')) closePopovers();
        });
        document.addEventListener('keydown', function (e) {
            if (e.key === 'Escape') closePopovers();
        });
    }

    function openUserSettings() {
        var tries = 0;
        function tryOpen() {
            if (document.getElementById('userSettingsModal')) {
                if (typeof showUserSettings === 'function') showUserSettings();
                return;
            }
            if (tries++ < 40) setTimeout(tryOpen, 50);
        }
        tryOpen();
    }

    function buildModuleUrl(desc, extraHash, forceReload) {
        var sep = desc.url.indexOf('?') === -1 ? '?' : '&';
        var url = STATIC_BASE + '/' + desc.url + sep + 'embedded=1';
        if (forceReload) url += '&_r=' + Date.now();
        if (extraHash) url += extraHash;
        return url;
    }

    function getOrCreateModuleFrame(desc, extraHash) {
        var id = desc.id;
        var frame = frames[id];
        if (!frame) {
            frame = document.createElement('iframe');
            frame.className = 'module-frame';
            frame.setAttribute('title', t(desc.titleKey));
            frame.setAttribute('data-module', id);
            frame.setAttribute('allowfullscreen', 'true');
            frame.setAttribute('allow', 'fullscreen; clipboard-write; picture-in-picture');
            frame.src = buildModuleUrl(desc, extraHash);
            frame.addEventListener('load', function () {
                frame.classList.remove('loading');
            });
            document.getElementById('moduleStage').appendChild(frame);
            frames[id] = frame;
        } else if (extraHash) {
            // 目标模块已加载过时，仅改 hash 不会重新执行页面初始化逻辑，附加参数强制重载
            frame.src = buildModuleUrl(desc, extraHash, true);
        }
        return frame;
    }

    function hideAllViews() {
        document.querySelectorAll('.module-frame').forEach(function (f) {
            f.classList.remove('active');
        });
        if (helpFrame) helpFrame.classList.remove('active');
    }

    function showHelpView() {
        hideAllViews();
        if (!helpFrame) {
            helpFrame = document.createElement('iframe');
            helpFrame.className = 'module-frame help-frame';
            helpFrame.setAttribute('title', t('login.help_text'));
            helpFrame.src = STATIC_BASE + '/instruct/main_' + getLang() + '.html?embedded=1';
            helpLoadedLang = getLang();
            document.getElementById('moduleStage').appendChild(helpFrame);
        } else if (helpLoadedLang !== getLang()) {
            helpFrame.src = STATIC_BASE + '/instruct/main_' + getLang() + '.html?embedded=1';
            helpLoadedLang = getLang();
        }
        helpFrame.classList.add('active');
        currentView = 'help';
        currentModule = null;
        document.title = t('login.help_text');
        updateRailActive();
        updateHelpTooltip();
    }

    function updateHelpTooltip() {
        var tip = document.querySelector('#railHelpBtn .rail-tip');
        if (tip) tip.textContent = t('login.help_text');
    }

    function showModuleView(desc, extraHash) {
        hideAllViews();
        var frame = getOrCreateModuleFrame(desc, extraHash);
        frame.classList.add('active');
        currentView = desc.id;
        currentModule = desc.id;
        localStorage.setItem(STORAGE_LAST_MODULE, desc.id);
        document.title = t(desc.titleKey);
        updateRailActive();
    }

    function applyRoute(view, opts, pushHistory) {
        if (view !== 'help') {
            var desc = getModule(view);
            if (!desc || (desc.adminOnly && !isEmbeddedRouteAdmin())) {
                desc = getModule('files');
                view = 'files';
            }
            showModuleView(desc, opts && opts.hash);
        } else {
            showHelpView();
        }
        if (pushHistory) {
            var targetHash = '#/' + view;
            if (window.location.hash !== targetHash) {
                try {
                    history.pushState({ view: view }, '', targetHash);
                } catch (e) {
                    window.location.hash = targetHash;
                }
            }
        }
    }

    function routeFromLocation() {
        var hash = window.location.hash || '';
        var view = 'files';
        if (hash === '#/help' || hash === '#help') {
            view = 'help';
        } else if (hash.indexOf('#/') === 0) {
            view = hash.slice(2).split('?')[0];
        } else if (hash === '#settings' || hash === '#/models') {
            view = 'models';
        } else {
            var saved = localStorage.getItem(STORAGE_LAST_MODULE);
            if (saved && getModule(saved)) view = saved;
        }
        var desc = getModule(view);
        if (view !== 'help' && (!desc || (desc.adminOnly && !isEmbeddedRouteAdmin()))) {
            view = 'files';
        }
        applyRoute(view, null, false);
    }

    async function init() {
        if (initializing) return;
        initializing = true;
        try {
            if (typeof fetchCurrentUser === 'function') {
                await fetchCurrentUser();
            }
        } catch (e) {}
        await loadFeatureModules();
        renderRail();
        renderPopovers();
        bindBottomIcons();
        updateAvatar();
        window.addEventListener('popstate', routeFromLocation);
        window.addEventListener('hashchange', routeFromLocation);
        window.addEventListener('message', function (e) {
            if (e.origin !== window.location.origin) return;
            if (e.data && e.data.type === 'app-navigate' && e.data.module) {
                applyRoute(e.data.module, { hash: e.data.hash || null }, true);
            }
        });
        routeFromLocation();
        initializing = false;
    }

    if (document.readyState === 'loading') {
        document.addEventListener('DOMContentLoaded', init);
    } else {
        init();
    }
})();
