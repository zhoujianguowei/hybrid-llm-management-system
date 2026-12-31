// 文件批量操作（复制/移动/删除）前端实现（Windows 资源管理器风格）：
// - 单击选中（Ctrl 切换多选、Shift 范围选择），双击打开目录/预览文件
// - 鼠标按住拖动框选（Ctrl 拖动累加）单选/多选，选中态用背景色区分
// - 选中后右键弹出上下文菜单（打开/下载/重命名/复制到…/移动到…/删除），不再显示按钮条
// - 确认弹窗复用 /file/folder/summary 展示目录统计与 truncated 提示
// - 操作记录面板轮询 /file/operation/list、取消 /file/operation/cancel
// 由 files.html 在末尾加载（此时内联脚本已定义 renderFiles/renderListView/renderGridView 等全局函数，可包装）。
// 所有 DOM 均由本文件注入，files.html 只需加一个 link 与一个 script 标签，方便 cherry-pick 到 base 分支。

var foSelected = new Set();
var foAnchorPath = null;
var foMouse = null;
var foMarqueeEl = null;
var foMarqueeRaf = null;
var foMenuEl = null;
var foAutoScrollTimer = null;
var FO_AUTOSCROLL_EDGE = 44;
var FO_AUTOSCROLL_MAX = 20;

var foPending = null;
var foConfirmSeq = 0;
var foPropsSeq = 0;

var foOpPollTimer = null;
var foOpPollIntervalMs = 1500;
var foOpFetching = false;
var foOpsInitialized = false;
var foKnownOps = {};
var foLastOps = [];
var foHasRunningOp = false;
var foLastOpsHash = '';
var foLastOpFetch = 0;
var foOpFetchQueued = false;

var FO_OP_TYPES = {
    COPY: { labelKey: 'fm.op_type_copy', icon: 'bi-copy' },
    MOVE: { labelKey: 'fm.op_type_move', icon: 'bi-arrows-move' },
    DELETE: { labelKey: 'fm.op_type_delete', icon: 'bi-trash3' }
};
var FO_OP_STATUS = {
    RUNNING: { labelKey: 'fm.op_status_running', cls: 'running' },
    COMPLETED: { labelKey: 'fm.op_status_completed', cls: 'completed' },
    FAILED: { labelKey: 'fm.op_status_failed', cls: 'failed' },
    CANCELLED: { labelKey: 'fm.op_status_cancelled', cls: 'cancelled' }
};

function foOpLabel(operation) {
    var meta = FO_OP_TYPES[operation];
    return meta ? t(meta.labelKey) : String(operation || '');
}

function foFindFileByPath(path) {
    for (var i = 0; i < allFiles.length; i++) {
        if (allFiles[i] && allFiles[i].path === path) return allFiles[i];
    }
    return null;
}

function foSelectionPermFlags() {
    var canCopy = foSelected.size > 0;
    var canModify = foSelected.size > 0;
    foSelected.forEach(function (path) {
        var f = foFindFileByPath(path);
        if (!f) return;
        var perm = f.filePermission || 0;
        if (!hasDownloadPermission(perm)) canCopy = false;
        if (isPathProtected(perm) || !hasDeletePermission(perm)) canModify = false;
    });
    return { copy: canCopy, move: canModify, delete: canModify };
}

// ---------- 选择状态与渲染同步 ----------

function foSyncSelectionUi() {
    var count = foSelected.size;
    var pill = document.getElementById('foSelectedPill');
    if (pill) {
        pill.style.display = count > 0 ? 'inline-flex' : 'none';
        var txt = document.getElementById('foSelectedPillText');
        if (txt) txt.textContent = t('fm.op_selected_pill', { count: count });
    }
    document.querySelectorAll('#fileList tr').forEach(function (tr) {
        var f = tr.querySelector('.file-name');
        var raw = f ? f.getAttribute('data-path') : null;
        var path = raw ? decodeURIComponent(raw) : null;
        tr.classList.toggle('fo-selected-row', !!(path && foSelected.has(path)));
    });
    document.querySelectorAll('#fileGrid .file-card').forEach(function (card) {
        var raw = card.getAttribute('data-path');
        var path = raw ? decodeURIComponent(raw) : null;
        card.classList.toggle('selected', !!(path && foSelected.has(path)));
    });
}

function foPruneSelection() {
    if (!foSelected.size) return;
    var valid = {};
    (allFiles || []).forEach(function (f) {
        if (f && f.path) valid[f.path] = true;
    });
    var changed = false;
    Array.from(foSelected).forEach(function (p) {
        if (!valid[p]) {
            foSelected.delete(p);
            changed = true;
        }
    });
    if (changed) {
        if (foAnchorPath && !valid[foAnchorPath]) foAnchorPath = null;
        foSyncSelectionUi();
    }
}

function foClearSelection() {
    foSelected.clear();
    foAnchorPath = null;
    foSyncSelectionUi();
}

function foSelectAllVisible() {
    foSelected = new Set();
    (visibleFiles || []).forEach(function (f) {
        if (f && f.path) foSelected.add(f.path);
    });
    foAnchorPath = foFirstSelectedVisiblePath();
    foSyncSelectionUi();
}

function foFirstSelectedVisiblePath() {
    var vs = visibleFiles || [];
    for (var i = 0; i < vs.length; i++) {
        if (vs[i] && foSelected.has(vs[i].path)) return vs[i].path;
    }
    return null;
}

(function foWrapRenderers() {
    if (typeof renderListView === 'function') {
        var origRenderListView = renderListView;
        renderListView = function (files) {
            origRenderListView(files);
            foSyncSelectionUi();
        };
    }
    if (typeof renderGridView === 'function') {
        var origRenderGridView = renderGridView;
        renderGridView = function (files) {
            origRenderGridView(files);
            // 平铺视图不显示卡片的下载/重命名/删除悬浮按钮（单文件操作走右键菜单）
            var grid = document.getElementById('fileGrid');
            if (grid) grid.querySelectorAll('.card-actions').forEach(function (el) { el.remove(); });
            foSyncSelectionUi();
        };
    }
    if (typeof renderFiles === 'function') {
        var origRenderFiles = renderFiles;
        renderFiles = function () {
            foHideContextMenu();
            origRenderFiles();
            foPruneSelection();
            foSyncSelectionUi();
        };
    }
})();

(function foWrapTaskPanel() {
    if (typeof showTasks === 'function') {
        var origShowTasks = showTasks;
        showTasks = function () {
            foHideOpPanel();
            return origShowTasks();
        };
    }
})();

// 旧版单击即打开的行为改为：单击选中、双击打开（见 foHandleDblClick）
handleFileClick = function () { };
handleGridClick = function () { };

// ---------- 命中判定 ----------

function foIsInFileView(target) {
    if (!target || !target.closest) return false;
    if (currentView === 'grid') return !!target.closest('#fileGrid');
    return !!target.closest('#tableViewContainer');
}

function foShouldIgnoreMouseTarget(target) {
    if (!target || !target.closest) return false;
    return !!target.closest('button, a, input, th, .resize-handle, .card-actions, .action-btn, .card-action-btn');
}

function foIsScrollbarClick(event) {
    var container = currentView === 'grid' ? document.getElementById('fileGrid') : document.getElementById('tableViewContainer');
    if (!container) return false;
    if (event.target === container) {
        return event.offsetX > container.clientWidth || event.offsetY > container.clientHeight;
    }
    return false;
}

function foItemPathFromElement(el) {
    if (!el || !el.closest) return null;
    var tr = el.closest('#fileList tr');
    if (tr) {
        var f = tr.querySelector('.file-name');
        if (f && f.getAttribute('data-path')) return decodeURIComponent(f.getAttribute('data-path'));
        return null;
    }
    var card = el.closest('.file-card');
    if (card && card.getAttribute('data-path')) return decodeURIComponent(card.getAttribute('data-path'));
    return null;
}

// ---------- 框选（鼠标滑动选择） ----------

function foEnsureMarquee() {
    if (!foMarqueeEl) {
        foMarqueeEl = document.createElement('div');
        foMarqueeEl.className = 'fo-marquee';
        foMarqueeEl.id = 'foMarquee';
        foMarqueeEl.style.display = 'none';
        document.body.appendChild(foMarqueeEl);
    }
    return foMarqueeEl;
}

function foShowMarquee(x1, y1, x2, y2) {
    var el = foEnsureMarquee();
    el.style.display = 'block';
    el.style.left = Math.min(x1, x2) + 'px';
    el.style.top = Math.min(y1, y2) + 'px';
    el.style.width = Math.abs(x2 - x1) + 'px';
    el.style.height = Math.abs(y2 - y1) + 'px';
}

function foHideMarquee() {
    if (foMarqueeEl) foMarqueeEl.style.display = 'none';
}

// 细长的拖动（近似竖线/横线）按 4px 宽度扩展，保证沿行/卡片滑动也能命中
function foMarqueeRect(x1, y1, x2, y2) {
    var left = Math.min(x1, x2), right = Math.max(x1, x2);
    var top = Math.min(y1, y2), bottom = Math.max(y1, y2);
    if (right - left < 4) {
        var cx = (left + right) / 2;
        left = cx - 2;
        right = cx + 2;
    }
    if (bottom - top < 4) {
        var cy = (top + bottom) / 2;
        top = cy - 2;
        bottom = cy + 2;
    }
    return { left: left, right: right, top: top, bottom: bottom };
}

function foGetScrollContainer() {
    return currentView === 'grid' ? document.getElementById('fileGrid') : document.getElementById('tableViewContainer');
}

// 框选按滚动内容坐标计算矩形：起点固定在内容坐标，终点随滚动偏移，选中区域始终是连续矩形
function foMarqueeSelectedPaths(state, x2, y2) {
    var container = foGetScrollContainer();
    var scrollLeft = container ? container.scrollLeft : 0;
    var scrollTop = container ? container.scrollTop : 0;
    var rect = foMarqueeRect(state.startContentX, state.startContentY, x2 + scrollLeft, y2 + scrollTop);
    var result = new Set();
    var els = currentView === 'grid' ? document.querySelectorAll('#fileGrid .file-card') : document.querySelectorAll('#fileList tr');
    els.forEach(function (el) {
        var path;
        if (currentView === 'grid') {
            var raw = el.getAttribute('data-path');
            if (!raw) return;
            path = decodeURIComponent(raw);
        } else {
            var f = el.querySelector('.file-name');
            var rawPath = f ? f.getAttribute('data-path') : null;
            if (!rawPath) return;
            path = decodeURIComponent(rawPath);
        }
        var r = el.getBoundingClientRect();
        var elLeft = r.left + scrollLeft, elRight = r.right + scrollLeft;
        var elTop = r.top + scrollTop, elBottom = r.bottom + scrollTop;
        var overlapX = Math.min(rect.right, elRight) - Math.max(rect.left, elLeft);
        var overlapY = Math.min(rect.bottom, elBottom) - Math.max(rect.top, elTop);
        if (overlapX > 0 && overlapY > 0) result.add(path);
    });
    return result;
}

function foComputeMarqueeSelection(state, x2, y2) {
    var hit = foMarqueeSelectedPaths(state, x2, y2);
    var next = state.ctrl ? new Set(state.baseSelection) : new Set();
    hit.forEach(function (p) { next.add(p); });
    foSelected = next;
    foSyncSelectionUi();
}

// 选框视觉跟随滚动：起点在屏幕上的位置随内容滚动，超出滚动容器可视区时裁剪
function foUpdateMarqueeVisual(state) {
    if (!state || !state.moved) return;
    var container = foGetScrollContainer();
    var scrollLeft = container ? container.scrollLeft : 0;
    var scrollTop = container ? container.scrollTop : 0;
    var rect = foMarqueeRect(state.startContentX, state.startContentY,
        state.lastX + scrollLeft, state.lastY + scrollTop);
    var left = rect.left - scrollLeft;
    var right = rect.right - scrollLeft;
    var top = rect.top - scrollTop;
    var bottom = rect.bottom - scrollTop;
    if (container) {
        var cr = container.getBoundingClientRect();
        left = Math.max(left, cr.left);
        right = Math.min(right, cr.right);
        top = Math.max(top, cr.top);
        bottom = Math.min(bottom, cr.bottom);
        if (right <= left || bottom <= top) {
            foHideMarquee();
            return;
        }
    }
    foShowMarquee(left, top, right, bottom);
}

// 拖拽选框靠近/越过滚动容器上下左右边缘时自动滚动，滚动后按内容坐标矩形重新计算选中项并更新选框
function foAutoScrollTick() {
    foAutoScrollTimer = null;
    if (!foMouse || !foMouse.moved) return;
    var container = foGetScrollContainer();
    if (container) {
        var rect = container.getBoundingClientRect();
        var x = foMouse.lastX, y = foMouse.lastY;
        var dx = 0, dy = 0;
        if (y < rect.top + FO_AUTOSCROLL_EDGE) {
            var dt = (rect.top + FO_AUTOSCROLL_EDGE - y) / FO_AUTOSCROLL_EDGE;
            dy = -Math.ceil(Math.min(1, dt) * FO_AUTOSCROLL_MAX);
        } else if (y > rect.bottom - FO_AUTOSCROLL_EDGE) {
            var db = (y - (rect.bottom - FO_AUTOSCROLL_EDGE)) / FO_AUTOSCROLL_EDGE;
            dy = Math.ceil(Math.min(1, db) * FO_AUTOSCROLL_MAX);
        }
        if (x < rect.left + FO_AUTOSCROLL_EDGE) {
            var dl = (rect.left + FO_AUTOSCROLL_EDGE - x) / FO_AUTOSCROLL_EDGE;
            dx = -Math.ceil(Math.min(1, dl) * FO_AUTOSCROLL_MAX);
        } else if (x > rect.right - FO_AUTOSCROLL_EDGE) {
            var dr = (x - (rect.right - FO_AUTOSCROLL_EDGE)) / FO_AUTOSCROLL_EDGE;
            dx = Math.ceil(Math.min(1, dr) * FO_AUTOSCROLL_MAX);
        }
        if (dx || dy) {
            var beforeTop = container.scrollTop, beforeLeft = container.scrollLeft;
            container.scrollTop += dy;
            container.scrollLeft += dx;
            if (container.scrollTop !== beforeTop || container.scrollLeft !== beforeLeft) {
                foUpdateMarqueeVisual(foMouse);
                foComputeMarqueeSelection(foMouse, foMouse.lastX, foMouse.lastY);
            }
        }
    }
    foAutoScrollTimer = setTimeout(foAutoScrollTick, 16);
}

function foStartAutoScroll() {
    if (!foAutoScrollTimer) foAutoScrollTimer = setTimeout(foAutoScrollTick, 16);
}

function foStopAutoScroll() {
    if (foAutoScrollTimer) {
        clearTimeout(foAutoScrollTimer);
        foAutoScrollTimer = null;
    }
}

function foCancelMouseInteraction() {
    foMouse = null;
    foStopAutoScroll();
    if (foMarqueeRaf) {
        cancelAnimationFrame(foMarqueeRaf);
        foMarqueeRaf = null;
    }
    foHideMarquee();
    document.body.classList.remove('fo-dragging');
}

function foSelectRange(clickedPath) {
    var paths = (visibleFiles || []).map(function (f) { return f.path; });
    var a = paths.indexOf(foAnchorPath);
    var b = paths.indexOf(clickedPath);
    if (a === -1 || b === -1) {
        foSelected = new Set([clickedPath]);
        foAnchorPath = clickedPath;
    } else {
        var start = Math.min(a, b), end = Math.max(a, b);
        foSelected = new Set(paths.slice(start, end + 1));
    }
    foSyncSelectionUi();
}

document.addEventListener('mousedown', function (event) {
    if (foIsContextMenuOpen() && foMenuEl && !foMenuEl.contains(event.target)) foHideContextMenu();
}, true);

document.addEventListener('mousedown', function (event) {
    if (event.button !== 0) return;
    if (!foIsInFileView(event.target)) return;
    if (foShouldIgnoreMouseTarget(event.target)) return;
    if (foIsScrollbarClick(event)) return;
    var startContainer = foGetScrollContainer();
    foMouse = {
        startX: event.clientX, startY: event.clientY,
        lastX: event.clientX, lastY: event.clientY,
        startContentX: event.clientX + (startContainer ? startContainer.scrollLeft : 0),
        startContentY: event.clientY + (startContainer ? startContainer.scrollTop : 0),
        moved: false,
        itemPath: foItemPathFromElement(event.target),
        ctrl: event.ctrlKey || event.metaKey,
        shift: event.shiftKey
    };
});

document.addEventListener('mousemove', function (event) {
    if (!foMouse) return;
    var dx = event.clientX - foMouse.startX, dy = event.clientY - foMouse.startY;
    if (!foMouse.moved) {
        if (Math.abs(dx) + Math.abs(dy) < 5) return;
        foMouse.moved = true;
        foMouse.baseSelection = foMouse.ctrl ? new Set(foSelected) : new Set();
        document.body.classList.add('fo-dragging');
        foStartAutoScroll();
    }
    foMouse.lastX = event.clientX;
    foMouse.lastY = event.clientY;
    foUpdateMarqueeVisual(foMouse);
    if (!foMarqueeRaf) {
        foMarqueeRaf = requestAnimationFrame(function () {
            foMarqueeRaf = null;
            if (foMouse && foMouse.moved) {
                foComputeMarqueeSelection(foMouse, foMouse.lastX, foMouse.lastY);
            }
        });
    }
});

document.addEventListener('mouseup', function (event) {
    if (!foMouse) return;
    var state = foMouse;
    foMouse = null;
    if (foMarqueeRaf) {
        cancelAnimationFrame(foMarqueeRaf);
        foMarqueeRaf = null;
    }
    foStopAutoScroll();
    if (state.moved) {
        foComputeMarqueeSelection(state, state.lastX, state.lastY);
        foHideMarquee();
        document.body.classList.remove('fo-dragging');
        foAnchorPath = foFirstSelectedVisiblePath();
        return;
    }
    if (state.itemPath) {
        if (state.shift && foAnchorPath && foAnchorPath !== state.itemPath) {
            foSelectRange(state.itemPath);
        } else {
            if (state.ctrl) {
                if (foSelected.has(state.itemPath)) foSelected.delete(state.itemPath);
                else foSelected.add(state.itemPath);
            } else {
                foSelected = new Set([state.itemPath]);
            }
            foAnchorPath = state.itemPath;
            foSyncSelectionUi();
        }
    } else if (!state.ctrl && foSelected.size) {
        foSelected.clear();
        foAnchorPath = null;
        foSyncSelectionUi();
    }
});

window.addEventListener('blur', function () {
    if (foMouse) foCancelMouseInteraction();
});

// ---------- 双击打开目录 / 预览文件 ----------

function foHandleDblClick(event) {
    if (foShouldIgnoreMouseTarget(event.target)) return;
    var path = foItemPathFromElement(event.target);
    if (!path) return;
    foOpenItem(path);
}

function foOpenItem(path) {
    var f = foFindFileByPath(path);
    if (!f) return;
    var perm = f.filePermission || 0;
    if (f.isDirectory) {
        if (!hasExecutePermission(perm)) {
            showToast(t('fm.toast_no_access'), 'error');
            return;
        }
        navigateTo(path, perm);
        return;
    }
    var mimeType = f.mimeType || '';
    if (mimeType && mimeType.startsWith('video/') && !isPreviewable(mimeType)) {
        // 浏览器不支持该视频容器：直接提示，不打开预览弹窗
        if (mimeType === 'video/x-matroska') {
            showAlert(t('fm.toast_video_fail') + t('fm.toast_video_mkv'));
        } else {
            showAlert(t('fm.toast_preview_fail'));
        }
        return;
    }
    if (!isPreviewable(mimeType)) {
        showAlert(t('fm.toast_preview_fail'));
        return;
    }
    openPreview(path, mimeType);
}

// ---------- 右键上下文菜单 ----------

function foEnsureMenu() {
    if (!foMenuEl) {
        foMenuEl = document.createElement('div');
        foMenuEl.id = 'foContextMenu';
        foMenuEl.className = 'fo-context-menu';
        foMenuEl.style.display = 'none';
        document.body.appendChild(foMenuEl);
    }
    return foMenuEl;
}

function foIsContextMenuOpen() {
    return !!(foMenuEl && foMenuEl.style.display !== 'none');
}

function foHideContextMenu() {
    if (foMenuEl) foMenuEl.style.display = 'none';
}

function foBuildContextMenuHtml() {
    var count = foSelected.size;
    var flags = foSelectionPermFlags();
    var disabledTitle = escapeAttr(t('file.operation_permission_denied'));
    var items = [];
    items.push('<div class="fo-menu-header">' + escapeHtml(t('fm.op_selected_count', { count: count })) + '</div>');
    if (count === 1) {
        var path = foSelected.values().next().value;
        var f = foFindFileByPath(path);
        if (f) {
            var isDir = !!f.isDirectory;
            var perm = f.filePermission || 0;
            items.push('<button class="fo-menu-item" type="button" onclick="foMenuAction(\'open\')">' +
                '<i class="bi ' + (isDir ? 'bi-folder2-open' : 'bi-eye') + '"></i><span>' +
                escapeHtml(t(isDir ? 'fm.op_menu_open' : 'fm.op_menu_preview')) + '</span></button>');
            if (hasDownloadPermission(perm)) {
                items.push('<button class="fo-menu-item" type="button" onclick="foMenuAction(\'download\')">' +
                    '<i class="bi bi-download"></i><span>' + escapeHtml(t('fm.perm_download')) + '</span></button>');
            }
            if (!isPathProtected(perm) && hasDeletePermission(perm)) {
                items.push('<button class="fo-menu-item" type="button" onclick="foMenuAction(\'rename\')">' +
                    '<i class="bi bi-pencil"></i><span>' + escapeHtml(t('fm.perm_rename')) + '</span></button>');
            }
            items.push('<div class="fo-menu-sep"></div>');
        }
    }
    items.push('<button class="fo-menu-item" type="button"' + (flags.copy ? '' : ' disabled title="' + disabledTitle + '"') +
        ' onclick="foMenuAction(\'copy\')"><i class="bi bi-copy"></i><span>' + escapeHtml(t('fm.op_copy_to')) + '</span></button>');
    items.push('<button class="fo-menu-item" type="button"' + (flags.move ? '' : ' disabled title="' + disabledTitle + '"') +
        ' onclick="foMenuAction(\'move\')"><i class="bi bi-arrows-move"></i><span>' + escapeHtml(t('fm.op_move_to')) + '</span></button>');
    items.push('<div class="fo-menu-sep"></div>');
    items.push('<button class="fo-menu-item fo-menu-danger" type="button"' + (flags.delete ? '' : ' disabled title="' + disabledTitle + '"') +
        ' onclick="foMenuAction(\'delete\')"><i class="bi bi-trash3"></i><span>' +
        escapeHtml(t(count > 1 ? 'fm.op_delete_selected' : 'fm.perm_delete')) + '</span></button>');
    if (count === 1) {
        items.push('<div class="fo-menu-sep"></div>');
        items.push('<button class="fo-menu-item" type="button" onclick="foMenuAction(\'properties\')">' +
            '<i class="bi bi-info-circle"></i><span>' + escapeHtml(t('fm.op_menu_properties')) + '</span></button>');
    }
    return items.join('');
}

function foShowContextMenu(x, y) {
    var menu = foEnsureMenu();
    menu.innerHTML = foBuildContextMenuHtml();
    menu.style.display = 'flex';
    menu.style.left = x + 'px';
    menu.style.top = y + 'px';
    var rect = menu.getBoundingClientRect();
    var maxX = window.innerWidth - rect.width - 8;
    var maxY = window.innerHeight - rect.height - 8;
    if (x > maxX) menu.style.left = Math.max(8, maxX) + 'px';
    if (y > maxY) menu.style.top = Math.max(8, maxY) + 'px';
}

function foMenuAction(action) {
    if (!foSelected.size) {
        foHideContextMenu();
        return;
    }
    var onlyPath = foSelected.values().next().value;
    var onlyFile = foFindFileByPath(onlyPath);
    foHideContextMenu();
    if (action === 'open') {
        foOpenItem(onlyPath);
    } else if (action === 'download') {
        if (onlyFile) handleDownload(onlyPath, !!onlyFile.isDirectory, onlyFile.size || 0);
    } else if (action === 'rename') {
        if (onlyFile) openRenameModal(onlyPath, !!onlyFile.isDirectory);
    } else if (action === 'properties') {
        foOpenProperties(onlyPath);
    } else if (action === 'copy') {
        foBeginOperation('COPY');
    } else if (action === 'move') {
        foBeginOperation('MOVE');
    } else if (action === 'delete') {
        foOpenConfirm('DELETE', '');
    }
}

document.addEventListener('contextmenu', function (event) {
    if (!foIsInFileView(event.target)) return;
    event.preventDefault();
    foHideContextMenu();
    if (foShouldIgnoreMouseTarget(event.target)) return;
    var itemPath = foItemPathFromElement(event.target);
    if (itemPath) {
        if (!foSelected.has(itemPath)) {
            foSelected = new Set([itemPath]);
            foAnchorPath = itemPath;
            foSyncSelectionUi();
        } else {
            foAnchorPath = itemPath;
        }
    } else if (!foSelected.size) {
        return;
    }
    foShowContextMenu(event.clientX, event.clientY);
});

window.addEventListener('resize', foHideContextMenu);

// ---------- DOM 注入：选中计数胶囊、工具栏按钮、操作面板、确认弹窗 ----------

function foInitUi() {
    var breadcrumbRight = document.querySelector('.breadcrumb-right');
    if (breadcrumbRight && !document.getElementById('foSelectedPill')) {
        breadcrumbRight.insertAdjacentHTML('afterbegin',
            '<span class="fo-selected-pill" id="foSelectedPill" style="display:none"><i class="bi bi-check2"></i> <span id="foSelectedPillText"></span></span>');
    }

    var taskBtn = document.getElementById('taskToolbarBtn');
    if (taskBtn && !document.getElementById('foOpToolbarBtn')) {
        var btn = document.createElement('button');
        btn.className = 'btn btn-secondary';
        btn.id = 'foOpToolbarBtn';
        btn.type = 'button';
        btn.innerHTML = '<i class="bi bi-arrows-move"></i> <span>' + escapeHtml(t('fm.op_panel_title')) + '</span>' +
            '<span class="toolbar-btn-badge" id="foOpToolbarBadge" style="display:none">0</span>';
        btn.addEventListener('click', foShowOpPanel);
        taskBtn.parentNode.appendChild(btn);
    }

    if (!document.getElementById('foOpPanel')) {
        document.body.insertAdjacentHTML('beforeend',
            '<div class="task-panel fo-op-panel" id="foOpPanel">' +
            '<div class="task-header"><span><i class="bi bi-arrows-move"></i> <span>' + escapeHtml(t('fm.op_panel_title')) + '</span></span>' +
            '<button class="task-close" type="button" onclick="foHideOpPanel()"><i class="bi bi-x-lg"></i></button></div>' +
            '<div class="task-list" id="foOpList"><div class="task-list-empty">' + escapeHtml(t('fm.op_panel_empty')) + '</div></div>' +
            '</div>');
    }

    if (!document.getElementById('foConfirmModal')) {
        document.body.insertAdjacentHTML('beforeend',
            '<div class="app-modal" id="foConfirmModal">' +
            '<div class="modal-dialog fo-confirm-dialog">' +
            '<div class="modal-header"><h3 id="foConfirmTitle"></h3><button class="modal-close" type="button" onclick="foCloseConfirm()"><i class="bi bi-x-lg"></i></button></div>' +
            '<div class="modal-body">' +
            '<div class="fo-confirm-block fo-confirm-target" id="foConfirmTarget" style="display:none"></div>' +
            '<div class="fo-confirm-block fo-confirm-items" id="foConfirmItems"></div>' +
            '<div class="fo-confirm-block fo-confirm-summary" id="foConfirmSummary"></div>' +
            '<div class="fo-confirm-hint" id="foConfirmHint"></div>' +
            '</div>' +
            '<div class="modal-footer">' +
            '<button class="btn btn-cancel" type="button" onclick="foCloseConfirm()">' + escapeHtml(t('common.cancel')) + '</button>' +
            '<button class="btn btn-primary" type="button" id="foConfirmBtn" onclick="foSubmitOperation()"></button>' +
            '</div></div></div>');
    }

    if (!document.getElementById('foPropsModal')) {
        document.body.insertAdjacentHTML('beforeend',
            '<div class="app-modal" id="foPropsModal">' +
            '<div class="modal-dialog fo-props-dialog">' +
            '<div class="modal-header"><h3 id="foPropsTitle"></h3><button class="modal-close" type="button" onclick="foCloseProps()"><i class="bi bi-x-lg"></i></button></div>' +
            '<div class="modal-body" id="foPropsBody"></div>' +
            '<div class="modal-footer">' +
            '<button class="btn btn-cancel" type="button" onclick="foCloseProps()">' + escapeHtml(t('common.close')) + '</button>' +
            '</div></div></div>');
    }

    var tableContainer = document.getElementById('tableViewContainer');
    if (tableContainer) {
        tableContainer.addEventListener('dblclick', foHandleDblClick);
        tableContainer.addEventListener('scroll', foHideContextMenu);
    }
    var gridEl = document.getElementById('fileGrid');
    if (gridEl) {
        gridEl.addEventListener('dblclick', foHandleDblClick);
        gridEl.addEventListener('scroll', foHideContextMenu);
    }
}

// ---------- 确认弹窗 ----------

function foBeginOperation(operation) {
    if (!foSelected.size) return;
    if (operation === 'DELETE') {
        foOpenConfirm('DELETE', '');
        return;
    }
    // 复用现有目录选择器（bootstrap modal）
    setFileBrowserOnConfirm(function (selectedPath) {
        hideFileBrowserModal(function () {
            setTimeout(function () {
                var backdrops = document.querySelectorAll('.modal-backdrop');
                backdrops.forEach(function (b) { b.remove(); });
                if (document.body.classList.contains('modal-open')) document.body.classList.remove('modal-open');
                foOpenConfirm(operation, selectedPath);
            }, 50);
        });
    });
    openFileBrowser('', 'directory');
}

function foOpenConfirm(operation, targetPath) {
    var paths = Array.from(foSelected);
    if (!paths.length) return;
    foPending = { operation: operation, targetPath: targetPath || '', paths: paths };
    var seq = ++foConfirmSeq;
    var meta = FO_OP_TYPES[operation];
    var titleKey = operation === 'COPY' ? 'fm.op_confirm_copy_title'
        : (operation === 'MOVE' ? 'fm.op_confirm_move_title' : 'fm.op_confirm_delete_title');
    document.getElementById('foConfirmTitle').innerHTML = '<i class="bi ' + meta.icon + '"></i> ' + escapeHtml(t(titleKey));

    var targetEl = document.getElementById('foConfirmTarget');
    if (operation === 'DELETE') {
        targetEl.style.display = 'none';
        targetEl.innerHTML = '';
    } else {
        targetEl.style.display = 'flex';
        targetEl.innerHTML = '<span class="fo-confirm-label">' + escapeHtml(t('fm.op_target_dir')) + '</span>' +
            '<code class="fo-confirm-path" title="' + escapeAttr(targetPath) + '">' + escapeHtml(targetPath) + '</code>';
    }

    var showLimit = 8;
    var chips = '';
    paths.slice(0, showLimit).forEach(function (p) {
        var f = foFindFileByPath(p);
        var name = f && f.name ? f.name : String(p.split(/[\\/]/).pop() || p);
        var icon = f ? getDetailedFileIcon(f, !!f.isDirectory) : '<i class="bi bi-file-earmark"></i>';
        chips += '<span class="fo-confirm-chip" title="' + escapeAttr(p) + '"><span class="fo-chip-icon">' + icon + '</span><span class="fo-chip-name">' + escapeHtml(name) + '</span></span>';
    });
    if (paths.length > showLimit) {
        chips += '<span class="fo-confirm-chip fo-chip-more">' + escapeHtml(t('fm.op_more_items', { count: paths.length - showLimit })) + '</span>';
    }
    document.getElementById('foConfirmItems').innerHTML =
        '<div class="fo-confirm-items-title">' + escapeHtml(t('fm.op_selected_count', { count: paths.length })) + '</div>' +
        '<div class="fo-confirm-chip-list">' + chips + '</div>';

    var hintEl = document.getElementById('foConfirmHint');
    hintEl.className = 'fo-confirm-hint' + (operation === 'DELETE' ? ' fo-hint-danger' : '');
    hintEl.textContent = t(operation === 'DELETE' ? 'fm.op_delete_hint'
        : (operation === 'MOVE' ? 'fm.op_move_hint' : 'fm.op_copy_hint'));

    var btn = document.getElementById('foConfirmBtn');
    btn.disabled = false;
    btn.textContent = t(operation === 'COPY' ? 'fm.op_confirm_copy_btn'
        : (operation === 'MOVE' ? 'fm.op_confirm_move_btn' : 'fm.op_confirm_delete_btn'));

    foRenderConfirmSummary(paths, seq);
    document.getElementById('foConfirmModal').classList.add('active');
}

function foRenderConfirmSummary(paths, seq) {
    var summaryEl = document.getElementById('foConfirmSummary');
    summaryEl.innerHTML = '';
    var selectedFiles = 0, fileBytes = 0, dirs = [];
    paths.forEach(function (p) {
        var f = foFindFileByPath(p);
        if (!f) return;
        if (f.isDirectory) dirs.push(f);
        else {
            selectedFiles++;
            fileBytes += (f.size || 0);
        }
    });
    if (!dirs.length) {
        if (selectedFiles) {
            summaryEl.innerHTML = '<i class="bi bi-bar-chart"></i> ' + escapeHtml(t('fm.op_summary_line', {
                files: selectedFiles, folders: 0, size: formatSize(fileBytes)
            }));
        }
        return;
    }
    // 目录统计走 /file/folder/summary（需目录 EXECUTE 权限）；选得太多时不做批量扫描，避免阻塞
    var eligible = dirs.filter(function (f) { return hasExecutePermission(f.filePermission || 0); });
    if (!eligible.length || eligible.length > 10) return;
    summaryEl.innerHTML = '<span class="loading"></span> ' + escapeHtml(t('fm.op_summary_loading'));
    Promise.all(eligible.map(function (f) {
        return api('/file/folder/summary?path=' + encodeURIComponent(f.path)).catch(function () { return null; });
    })).then(function (results) {
        if (seq !== foConfirmSeq || !foPending) return;
        var files = selectedFiles, folders = dirs.length, size = fileBytes, truncated = false, ok = 0;
        results.forEach(function (r) {
            if (r && r.success && r.data) {
                ok++;
                files += r.data.fileCount || 0;
                folders += r.data.folderCount || 0;
                size += r.data.totalSize || 0;
                if (r.data.truncated) truncated = true;
            }
        });
        if (ok === 0) {
            summaryEl.innerHTML = '';
            return;
        }
        var html = '<i class="bi bi-bar-chart"></i> ' + escapeHtml(t('fm.op_summary_line', {
            files: files, folders: folders, size: formatSize(size)
        }));
        if (truncated) {
            html += '<div class="fo-summary-truncated"><i class="bi bi-exclamation-triangle-fill"></i> ' + escapeHtml(t('fm.op_summary_truncated')) + '</div>';
        }
        summaryEl.innerHTML = html;
    });
}

function foCloseConfirm() {
    foConfirmSeq++;
    foPending = null;
    var modal = document.getElementById('foConfirmModal');
    if (modal) modal.classList.remove('active');
    var btn = document.getElementById('foConfirmBtn');
    if (btn) btn.disabled = false;
}

// ---------- 属性弹窗：文件展示列表返回的 FileInfo 字段，目录走 /file/folder/summary ----------

function foFormatDate(ms) {
    if (typeof ms !== 'number' || !isFinite(ms) || ms <= 0) return '—';
    return new Date(ms).toLocaleString(getLang() === 'zh' ? 'zh-CN' : 'en-US');
}

function foFormatDuration(ms) {
    if (typeof ms !== 'number' || !isFinite(ms) || ms < 0) return '--';
    var totalSeconds = Math.max(0, Math.round(ms / 1000));
    if (totalSeconds < 60) return t('fm.op_duration_seconds', { seconds: totalSeconds });
    var minutes = Math.floor(totalSeconds / 60);
    var seconds = totalSeconds % 60;
    if (minutes < 60) return t('fm.op_duration_minutes', { minutes: minutes, seconds: seconds });
    var hours = Math.floor(minutes / 60);
    minutes = minutes % 60;
    return t('fm.op_duration_hours', { hours: hours, minutes: minutes });
}

function foFormatPermission(perm) {
    if (perm === undefined || perm === null) return '—';
    var value = Number(perm) || 0;
    var names = [];
    if (value & 0x0001) names.push(t('perm.read'));
    if (value & 0x0004) names.push(t('perm.execute'));
    if (value & 0x0010) names.push(t('perm.download'));
    if (value & 0x0040) names.push(t('perm.upload'));
    if (value & 0x0100) names.push(t('perm.delete'));
    if (value & 0x0400) names.push(t('perm.protected'));
    var hex = '0x' + value.toString(16).toUpperCase();
    return names.length ? names.join(' / ') + ' (' + hex + ')' : hex;
}

function foPropsRow(labelKey, value, mono) {
    var shown = (value === null || value === undefined || value === '') ? '—' : String(value);
    return '<div class="fo-props-row"><span class="fo-props-label">' + escapeHtml(t(labelKey)) + '</span>' +
        '<span class="fo-props-value' + (mono ? ' fo-props-mono' : '') + '">' + escapeHtml(shown) + '</span></div>';
}

function foPropsHeadHtml(f, name, path) {
    var icon = f ? getDetailedFileIcon(f, !!f.isDirectory) : '<i class="bi bi-file-earmark"></i>';
    return '<div class="fo-props-head">' +
        '<span class="fo-props-icon">' + icon + '</span>' +
        '<div class="fo-props-head-text">' +
        '<div class="fo-props-name" title="' + escapeAttr(name) + '">' + escapeHtml(name) + '</div>' +
        '<div class="fo-props-path-sub" title="' + escapeAttr(path) + '">' + escapeHtml(path) + '</div>' +
        '</div></div>';
}

function foOpenProperties(path) {
    var f = foFindFileByPath(path);
    if (!f) return;
    var modal = document.getElementById('foPropsModal');
    var body = document.getElementById('foPropsBody');
    if (!modal || !body) return;
    var seq = ++foPropsSeq;
    document.getElementById('foPropsTitle').innerHTML =
        '<i class="bi bi-info-circle"></i> ' + escapeHtml(t('fm.op_props_title'));
    var name = f.name || String(path.split(/[\\/]/).pop() || path);
    var shownPath = f.path || path;
    if (!f.isDirectory) {
        var rows = [];
        rows.push(foPropsRow('fm.op_props_name', name));
        rows.push(foPropsRow('fm.op_props_path', shownPath, true));
        rows.push(foPropsRow('fm.op_props_kind', t('fm.op_props_kind_file')));
        rows.push(foPropsRow('fm.op_props_file_type', f.type || '—'));
        rows.push(foPropsRow('fm.op_props_size', formatSize(f.size || 0)));
        rows.push(foPropsRow('fm.op_props_mime', f.mimeType || '—'));
        rows.push(foPropsRow('fm.op_props_modified', foFormatDate(f.lastModified)));
        rows.push(foPropsRow('fm.op_props_permission', foFormatPermission(f.filePermission)));
        // 先把内容填好再显示，避免出现一帧空弹窗
        body.innerHTML = foPropsHeadHtml(f, name, shownPath) +
            '<div class="fo-props-table">' + rows.join('') + '</div>';
        modal.classList.add('active');
        return;
    }
    body.innerHTML = foPropsHeadHtml(f, name, shownPath) +
        '<div class="fo-props-loading"><span class="loading"></span> ' + escapeHtml(t('fm.op_props_loading')) + '</div>';
    modal.classList.add('active');
    api('/file/folder/summary?path=' + encodeURIComponent(path)).then(function (result) {
        if (seq !== foPropsSeq || !modal.classList.contains('active')) return;
        if (!result || !result.success || !result.data) {
            body.innerHTML = foPropsHeadHtml(f, name, shownPath) +
                '<div class="fo-props-error">' + escapeHtml(t('fm.op_props_fail')) +
                (result ? escapeHtml(errorSuffix(result)) : '') + '</div>';
            return;
        }
        var d = result.data;
        var dirName = d.name || name;
        var dirPath = d.path || shownPath;
        var dirRows = [];
        dirRows.push(foPropsRow('fm.op_props_name', dirName));
        dirRows.push(foPropsRow('fm.op_props_path', dirPath, true));
        dirRows.push(foPropsRow('fm.op_props_kind', t('fm.op_props_kind_dir')));
        dirRows.push(foPropsRow('fm.op_props_modified', foFormatDate(d.lastModified)));
        dirRows.push(foPropsRow('fm.op_props_file_count', d.fileCount != null ? d.fileCount : '—'));
        dirRows.push(foPropsRow('fm.op_props_folder_count', d.folderCount != null ? d.folderCount : '—'));
        dirRows.push(foPropsRow('fm.op_props_total_size', formatSize(d.totalSize || 0)));
        var html = foPropsHeadHtml(f, dirName, dirPath) +
            '<div class="fo-props-table">' + dirRows.join('') + '</div>';
        if (d.truncated) {
            html += '<div class="fo-props-warn"><i class="bi bi-exclamation-triangle-fill"></i> ' +
                escapeHtml(t('fm.op_props_truncated')) + '</div>';
        }
        body.innerHTML = html;
    }).catch(function (err) {
        if (seq !== foPropsSeq || !modal.classList.contains('active')) return;
        body.innerHTML = foPropsHeadHtml(f, name, shownPath) +
            '<div class="fo-props-error">' + escapeHtml(t('fm.op_props_fail')) + '</div>';
        if (!isHandledApiError(err)) console.error('Folder summary error:', err);
    });
}

function foCloseProps() {
    foPropsSeq++;
    var modal = document.getElementById('foPropsModal');
    if (modal) modal.classList.remove('active');
}

async function foSubmitOperation() {
    if (!foPending) return;
    var payload = { operation: foPending.operation, pathList: foPending.paths.slice() };
    if (foPending.operation !== 'DELETE') payload.targetPath = foPending.targetPath;
    var btn = document.getElementById('foConfirmBtn');
    btn.disabled = true;
    try {
        var result = await api('/file/operation/execute', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify(payload)
        });
        btn.disabled = false;
        if (result.success) {
            var data = result.data || {};
            if (data.operationId) foKnownOps[data.operationId] = data.status || 'RUNNING';
            foCloseConfirm();
            foClearSelection();
            showToast(t('fm.op_started'), 'success');
            foShowOpPanel();
        } else {
            showToast(t('fm.op_start_failed') + errorSuffix(result), 'error');
        }
    } catch (err) {
        btn.disabled = false;
        console.error('File operation execute error:', err);
        if (isHandledApiError(err)) return;
        showToast(t('fm.op_start_failed'), 'error');
    }
}

// ---------- 操作记录面板与轮询 ----------

function foIsOpPanelOpen() {
    var panel = document.getElementById('foOpPanel');
    return !!(panel && panel.classList.contains('active'));
}

function foShowOpPanel() {
    var taskPanel = document.getElementById('taskPanel');
    if (taskPanel && taskPanel.classList.contains('active')) hideTasks();
    var panel = document.getElementById('foOpPanel');
    if (!panel) return;
    panel.classList.add('active');
    foLastOpsHash = '';
    foStartOpTimer();
    foUpdateOperations({ force: true });
}

function foHideOpPanel() {
    var panel = document.getElementById('foOpPanel');
    if (!panel) return;
    panel.classList.remove('active');
    foSyncOpTimer();
}

function foStartOpTimer() {
    if (!foOpPollTimer) {
        foOpPollTimer = setInterval(function () {
            foUpdateOperations({ silent: !foIsOpPanelOpen() });
        }, foOpPollIntervalMs);
    }
}

function foStopOpTimer() {
    if (foOpPollTimer) {
        clearInterval(foOpPollTimer);
        foOpPollTimer = null;
    }
}

function foSyncOpTimer(running) {
    if (running !== undefined) foHasRunningOp = running > 0;
    if (foIsOpPanelOpen() || foHasRunningOp) foStartOpTimer();
    else foStopOpTimer();
}

async function foUpdateOperations(options) {
    options = options || {};
    if (foOpFetching) {
        if (options.force) foOpFetchQueued = true;
        return;
    }
    var now = Date.now();
    if (!options.force && now - foLastOpFetch < 500) return;
    foLastOpFetch = now;
    foOpFetching = true;
    try {
        var result = await api('/file/operation/list');
        if (result.success) {
            var ops = result.data || [];
            // 本地已取消的操作，忽略取消前发出的旧列表响应里的 RUNNING，避免界面回退
            ops = ops.map(function (op) {
                if (op.status === 'RUNNING' && foKnownOps[op.operationId] === 'CANCELLED') {
                    var patched = Object.assign({}, op);
                    patched.status = 'CANCELLED';
                    if (!patched.completedTime) patched.completedTime = Date.now();
                    return patched;
                }
                return op;
            });
            foLastOps = ops;
            var running = 0;
            var needRefresh = false;
            ops.forEach(function (op) {
                if (op.status === 'RUNNING') running++;
                var prev = foKnownOps[op.operationId];
                if (prev === 'RUNNING' && op.status !== 'RUNNING') {
                    foNotifyOpFinished(op);
                    needRefresh = true;
                } else if (prev === undefined && foOpsInitialized && op.status !== 'RUNNING') {
                    foNotifyOpFinished(op);
                    needRefresh = true;
                }
                foKnownOps[op.operationId] = op.status;
            });
            foOpsInitialized = true;
            foUpdateOpBadge(running);
            var dataStr = JSON.stringify(ops);
            if (dataStr !== foLastOpsHash) {
                foLastOpsHash = dataStr;
                if (foIsOpPanelOpen()) foRenderOps(ops);
            }
            foSyncOpTimer(running);
            if (needRefresh && !isRootView) refresh();
        } else if (!options.silent) {
            showToast(t('fm.op_list_failed') + errorSuffix(result), 'error');
        }
    } catch (err) {
        if (!isHandledApiError(err)) console.error('File operation list error:', err);
        if (!options.silent) showToast(t('fm.op_list_failed'), 'error');
    } finally {
        foOpFetching = false;
        if (foOpFetchQueued) {
            foOpFetchQueued = false;
            foUpdateOperations({ force: true, silent: true });
        }
    }
}

function foUpdateOpBadge(running) {
    var badge = document.getElementById('foOpToolbarBadge');
    if (!badge) return;
    badge.textContent = String(running);
    badge.style.display = running > 0 ? 'inline-flex' : 'none';
    badge.title = running > 0 ? t('fm.op_badge_title', { count: running }) : '';
}

function foNotifyOpFinished(op) {
    var label = foOpLabel(op.operation);
    var failed = op.failedCount || 0;
    if (op.status === 'COMPLETED') {
        showToast(t('fm.op_done_toast', {
            op: label, success: op.successCount || 0, skip: op.skipCount || 0, failed: failed
        }), failed > 0 ? 'error' : 'success', 6000);
    } else if (op.status === 'FAILED') {
        showToast(t('fm.op_failed_toast', { op: label }), 'error', 6000);
    } else if (op.status === 'CANCELLED') {
        showToast(t('fm.op_cancelled_toast', { op: label }), 'info', 6000);
    }
}

function foRenderOps(ops) {
    var list = document.getElementById('foOpList');
    if (!list) return;
    var showOps = ops.slice(0, 30);
    if (!showOps.length) {
        list.innerHTML = '<div class="task-list-empty">' + escapeHtml(t('fm.op_panel_empty')) + '</div>';
        return;
    }
    list.innerHTML = showOps.map(function (op) {
        var typeMeta = FO_OP_TYPES[op.operation] || { icon: 'bi-file-earmark' };
        var statusMeta = FO_OP_STATUS[op.status] || { labelKey: '', cls: 'running' };
        var totalCount = op.totalCount || 0;
        var doneCount = (op.successCount || 0) + (op.skipCount || 0) + (op.failedCount || 0);
        var pct;
        if (typeof op.progressPercentage === 'number' && isFinite(op.progressPercentage)) {
            pct = op.progressPercentage;
        } else if (totalCount > 0) {
            // 按已处理文件数（成功 + 跳过 + 失败）占总文件数，跳过项也计入进度
            pct = doneCount / totalCount * 100;
        } else if (op.totalBytesLength > 0) {
            pct = (op.transferredBytesLength || 0) / op.totalBytesLength * 100;
        } else {
            pct = 0;
        }
        if (op.status === 'COMPLETED') pct = 100;
        pct = Math.max(0, Math.min(100, pct));

        var parts = [];
        parts.push('<div class="fo-op-top">' +
            '<span class="fo-op-title"><i class="bi ' + typeMeta.icon + '"></i> ' + escapeHtml(foOpLabel(op.operation)) +
            ' <span class="fo-op-status ' + statusMeta.cls + '">' + escapeHtml(t(statusMeta.labelKey)) + '</span></span>');
        if (op.status === 'RUNNING') {
            parts.push('<button class="fo-op-cancel-btn" type="button" onclick="foCancelOperation(this, \'' + escapeAttr(op.operationId) + '\')">' +
                '<i class="bi bi-x-circle"></i> ' + escapeHtml(t('fm.op_cancel')) + '</button>');
        }
        parts.push('</div>');
        parts.push('<div class="fo-op-progress"><div class="fo-op-progress-fill ' + statusMeta.cls + '" style="width:' + pct.toFixed(1) + '%"></div></div>');
        parts.push('<div class="fo-op-meta">' + escapeHtml(t('fm.op_progress_percent', { percent: pct.toFixed(1) })) +
            ' · ' + escapeHtml(t('fm.op_counts', {
                success: op.successCount || 0, skip: op.skipCount || 0, failed: op.failedCount || 0, total: totalCount
            })) + '</div>');
        if (op.totalBytesLength > 0) {
            parts.push('<div class="fo-op-meta">' + escapeHtml(t('fm.op_bytes', {
                done: formatSize(op.transferredBytesLength || 0), total: formatSize(op.totalBytesLength)
            })) + '</div>');
        }
        if (op.status === 'RUNNING' && typeof op.transferSpeed === 'number' && op.transferSpeed > 0) {
            parts.push('<div class="fo-op-meta fo-op-speed">' + escapeHtml(t('fm.op_speed_eta', {
                speed: formatSize(op.transferSpeed), eta: foFormatDuration(op.estimatedRemainingTime)
            })) + '</div>');
        }
        if (op.status === 'RUNNING' && op.currentPath) {
            parts.push('<div class="fo-op-path" title="' + escapeAttr(op.currentPath) + '">' +
                escapeHtml(t('fm.op_current_path')) + ': ' + escapeHtml(op.currentPath) + '</div>');
        }
        if (op.operation !== 'DELETE' && op.targetPath) {
            parts.push('<div class="fo-op-path" title="' + escapeAttr(op.targetPath) + '">' +
                escapeHtml(t('fm.op_target_path')) + ': ' + escapeHtml(op.targetPath) + '</div>');
        }
        var reasons = op.failedReasons || {};
        var reasonKeys = Object.keys(reasons);
        if (reasonKeys.length) {
            var reasonHtml = reasonKeys.map(function (k) {
                return '<span class="fo-op-reason">' + escapeHtml(t(k)) + ' ×' + reasons[k] + '</span>';
            }).join('');
            parts.push('<div class="fo-op-reasons">' + escapeHtml(t('fm.op_failed_reasons')) + reasonHtml + '</div>');
        }
        return '<div class="task-item fo-op-item">' + parts.join('') + '</div>';
    }).join('');
}

async function foCancelOperation(btn, operationId) {
    if (btn) btn.disabled = true;
    try {
        var result = await api('/file/operation/cancel?operationId=' + encodeURIComponent(operationId), { method: 'POST' });
        if (result.success && result.data === true) {
            var now = Date.now();
            foKnownOps[operationId] = 'CANCELLED';
            foLastOps = foLastOps.map(function (op) {
                if (op.operationId !== operationId) return op;
                var patched = Object.assign({}, op);
                patched.status = 'CANCELLED';
                if (!patched.completedTime) patched.completedTime = now;
                patched.currentTimeInMillis = now;
                return patched;
            });
            if (foIsOpPanelOpen()) foRenderOps(foLastOps);
            var running = foLastOps.filter(function (op) { return op.status === 'RUNNING'; }).length;
            foUpdateOpBadge(running);
            foSyncOpTimer(running);
            showToast(t('fm.op_cancel_requested'), 'success');
            foUpdateOperations({ force: true, silent: true });
        } else {
            showToast(t('fm.op_cancel_failed'), 'error');
            if (btn) btn.disabled = false;
        }
    } catch (err) {
        if (btn) btn.disabled = false;
        console.error('Cancel operation error:', err);
        if (isHandledApiError(err)) return;
        showToast(t('fm.op_cancel_failed'), 'error');
    }
}

// Esc 关闭右键菜单/确认弹窗；Ctrl+A 全选当前可见项
document.addEventListener('keydown', function (event) {
    if (event.key === 'Escape') {
        if (foIsContextMenuOpen()) {
            foHideContextMenu();
            return;
        }
        var propsModal = document.getElementById('foPropsModal');
        if (propsModal && propsModal.classList.contains('active')) {
            foCloseProps();
            return;
        }
        var modal = document.getElementById('foConfirmModal');
        if (modal && modal.classList.contains('active')) foCloseConfirm();
        return;
    }
    if ((event.ctrlKey || event.metaKey) && (event.key === 'a' || event.key === 'A')) {
        var tag = ((event.target && event.target.tagName) || '').toLowerCase();
        if (tag === 'input' || tag === 'textarea' || (event.target && event.target.isContentEditable)) return;
        if (document.getElementById('previewModal').classList.contains('active')) return;
        if (document.querySelector('.app-modal.active, .perm-modal.active, .upload-modal.active')) return;
        event.preventDefault();
        foSelectAllVisible();
    }
});

foInitUi();
foUpdateOperations({ force: true, silent: true });
