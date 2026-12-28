-- SmartRent 智慧租房与房源运维管理平台 —— 动态菜单与角色权限配置
-- 一级目录 ID 段：2000~2004；二级菜单 ID 段：2100~2199；按钮权限略或随菜单分配

-- 一级目录
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
VALUES
(2000, '房源运营',   0, 1, 'rental',    NULL, '', '', 1, 0, 'M', '0', '0', '', 'build',     'admin', CURRENT_TIMESTAMP, '小区、房源与预约合同管理'),
(2001, '运维监测',   0, 2, 'iot',       NULL, '', '', 1, 0, 'M', '0', '0', '', 'monitor',   'admin', CURRENT_TIMESTAMP, '工单、智能设备与告警看板'),
(2002, 'AI 智能助手', 0, 3, 'ai',       'ai-assistant/index', '', 'AiAssistant', 1, 0, 'C', '0', '0', 'sr:ai:use', 'message', 'admin', CURRENT_TIMESTAMP, 'SmartRent AI 运维与找房助手'),
(2003, '租客门户',   0, 4, '/portal',   NULL, '', '', 0, 0, 'C', '0', '0', '', 'guide',     'admin', CURRENT_TIMESTAMP, '新窗口打开暖白极简租客门户')
ON CONFLICT (menu_id) DO NOTHING;

-- 房源运营子菜单
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
VALUES
(2101, '小区管理',   2000, 1, 'community', 'rental/community/index', '', 'SrCommunity', 1, 0, 'C', '0', '0', 'sr:community:list', 'tree',      'admin', CURRENT_TIMESTAMP, ''),
(2102, '房源台账',   2000, 2, 'house',     'rental/house/index',     '', 'SrHouse',     1, 0, 'C', '0', '0', 'sr:house:list',     'component', 'admin', CURRENT_TIMESTAMP, ''),
(2103, '看房预约',   2000, 3, 'booking',   'rental/booking/index',   '', 'SrBooking',   1, 0, 'C', '0', '0', 'sr:booking:list',   'date',      'admin', CURRENT_TIMESTAMP, ''),
(2104, '租约合同',   2000, 4, 'contract',  'rental/contract/index',  '', 'SrContract',  1, 0, 'C', '0', '0', 'sr:contract:list',  'documentation', 'admin', CURRENT_TIMESTAMP, ''),
(2105, '租金账单',   2000, 5, 'bill',      'rental/bill/index',      '', 'SrBill',      1, 0, 'C', '0', '0', 'sr:bill:list',      'money',     'admin', CURRENT_TIMESTAMP, ''),
(2106, '审批记录',   2000, 6, 'audit',     'rental/audit/index',     '', 'SrAudit',     1, 0, 'C', '0', '0', 'sr:audit:list',     'checkbox',  'admin', CURRENT_TIMESTAMP, '')
ON CONFLICT (menu_id) DO NOTHING;

-- 运维监测子菜单
INSERT INTO sys_menu (menu_id, menu_name, parent_id, order_num, path, component, query, route_name, is_frame, is_cache, menu_type, visible, status, perms, icon, create_by, create_time, remark)
VALUES
(2201, '运维看板',   2001, 1, 'dashboard', 'rental/dashboard/index', '', 'SrDashboard', 1, 0, 'C', '0', '0', 'sr:dashboard:view', 'chart',     'admin', CURRENT_TIMESTAMP, ''),
(2202, '报修保洁',   2001, 2, 'order',     'rental/order/index',     '', 'SrOrder',     1, 0, 'C', '0', '0', 'sr:order:list',     'tool',      'admin', CURRENT_TIMESTAMP, ''),
(2203, '智能设备',   2001, 3, 'device',    'rental/device/index',    '', 'SrDevice',    1, 0, 'C', '0', '0', 'sr:device:list',    'server',    'admin', CURRENT_TIMESTAMP, ''),
(2204, '监测与告警', 2001, 4, 'alert',     'rental/deviceData/index','', 'SrDeviceData',1, 0, 'C', '0', '0', 'sr:deviceData:list','bug',       'admin', CURRENT_TIMESTAMP, ''),
(2205, '告警规则',   2001, 5, 'alertRule', 'rental/alertRule/index', '', 'SrAlertRule', 1, 0, 'C', '0', '0', 'sr:alertRule:list', 'validCode', 'admin', CURRENT_TIMESTAMP, '')
ON CONFLICT (menu_id) DO NOTHING;

-- 修正“租客门户”路径为相对站内路径 /portal（避免硬编码本机端口），并统一有效侧边栏图标
UPDATE sys_menu SET path = '/portal', is_frame = 0 WHERE menu_id = 2003;
UPDATE sys_menu SET icon = 'component' WHERE menu_id = 2102;
UPDATE sys_menu SET icon = 'server' WHERE menu_id = 2203;

-- 给房东角色 (100) 授权：房源运营(除小区)、运维看板/工单/告警、AI助手、门户
INSERT INTO sys_role_menu (role_id, menu_id) VALUES
(100, 2000), (100, 2102), (100, 2103), (100, 2104), (100, 2105), (100, 2106),
(100, 2001), (100, 2201), (100, 2202), (100, 2203), (100, 2204),
(100, 2002), (100, 2003)
ON CONFLICT DO NOTHING;

-- 给租客角色 (101) 授权：AI助手、门户
INSERT INTO sys_role_menu (role_id, menu_id) VALUES
(101, 2002), (101, 2003)
ON CONFLICT DO NOTHING;
