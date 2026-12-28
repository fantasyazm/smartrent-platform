-- ============================================================================
-- SmartRent 智慧租房与房源运维管理平台 —— 一键演示数据还原脚本 (PostgreSQL 18)
-- 用途：可安全重复执行（幂等），将业务表与演示账号/菜单恢复至干净的演示环境初始态
-- 说明：仅清空并还原 SmartRent 12 张业务表 + ai_message，保留 RuoYi 系统基础配置
-- 执行方式：
--   psql -U postgres -h localhost -p 5432 -d smartrent -f reset_demo_data.sql
-- ============================================================================

BEGIN;

-- 1. 确保 AI 多用户会话联合索引存在
CREATE INDEX IF NOT EXISTS idx_ai_message_user_conv ON ai_message(user_id, conversation_id, id);

-- 2. 确保演示角色与用户存在（幂等）
INSERT INTO sys_role (role_id, role_name, role_key, role_sort, data_scope, menu_check_strictly, dept_check_strictly, status, del_flag, create_by, create_time, remark)
VALUES
(100, '房东管家', 'landlord', 3, '1', 1, 1, '0', '0', 'admin', CURRENT_TIMESTAMP, '可管理名下房源、审核看房预约、查看合同与账单'),
(101, '租客用户', 'tenant',   4, '1', 1, 1, '0', '0', 'admin', CURRENT_TIMESTAMP, '可使用租客门户浏览房源、预约看房、报修及 AI 找房')
ON CONFLICT (role_id) DO NOTHING;

INSERT INTO sys_user (user_id, dept_id, user_name, nick_name, user_type, email, phonenumber, sex, avatar, password, status, del_flag, pwd_update_date, create_by, create_time, remark)
VALUES
(100, 103, 'landlord1', '林致远（房东）', '00', 'landlord1@smartrent.cn', '13800001001', '0', '', '$2a$10$nHKn8ToUKKqGJBz3c9E2IOwsXfd0KF0.f9NoflN8yaXq3opnKMR26', '0', '0', CURRENT_TIMESTAMP, 'admin', CURRENT_TIMESTAMP, '演示房东账号'),
(101, 103, 'landlord2', '周静宜（房东）', '00', 'landlord2@smartrent.cn', '13800001002', '1', '', '$2a$10$nHKn8ToUKKqGJBz3c9E2IOwsXfd0KF0.f9NoflN8yaXq3opnKMR26', '0', '0', CURRENT_TIMESTAMP, 'admin', CURRENT_TIMESTAMP, '演示房东账号'),
(102, 105, 'tenant1',   '陈晓宇（租客）', '00', 'tenant1@smartrent.cn',   '13900002001', '0', '', '$2a$10$nHKn8ToUKKqGJBz3c9E2IOwsXfd0KF0.f9NoflN8yaXq3opnKMR26', '0', '0', CURRENT_TIMESTAMP, 'admin', CURRENT_TIMESTAMP, '演示租客账号'),
(103, 105, 'tenant2',   '苏念（租客）',   '00', 'tenant2@smartrent.cn',   '13900002002', '1', '', '$2a$10$nHKn8ToUKKqGJBz3c9E2IOwsXfd0KF0.f9NoflN8yaXq3opnKMR26', '0', '0', CURRENT_TIMESTAMP, 'admin', CURRENT_TIMESTAMP, '演示租客账号')
ON CONFLICT (user_id) DO NOTHING;

-- 为预置演示账号写入密码更新时间，避免演示登录时反复弹出“初始密码修改提示”遮挡界面
UPDATE sys_user SET pwd_update_date = CURRENT_TIMESTAMP WHERE user_id IN (100, 101, 102, 103) AND pwd_update_date IS NULL;

INSERT INTO sys_user_role (user_id, role_id) VALUES
(100, 100), (101, 100), (102, 101), (103, 101)
ON CONFLICT DO NOTHING;

-- 修正“租客门户”菜单为相对路径 /portal（消除硬编码端口），并修正有效侧边栏 SVG 图标
UPDATE sys_menu SET path = '/portal', is_frame = 0 WHERE menu_id = 2003;
UPDATE sys_menu SET icon = 'component' WHERE menu_id = 2102;
UPDATE sys_menu SET icon = 'server' WHERE menu_id = 2203;

-- 3. 清空全部 SmartRent 业务表与 AI 会话表并重置自增标识
TRUNCATE TABLE
    ai_message,
    sr_device_data,
    sr_alert_rule,
    sr_device,
    sr_service_order,
    sr_bill,
    sr_contract,
    sr_audit_record,
    sr_booking,
    sr_message,
    sr_favorite,
    sr_house,
    sr_community
RESTART IDENTITY CASCADE;

-- 4. 还原小区数据
INSERT INTO sr_community (community_id, name, district, subway_line, address, build_year, property_fee, total_buildings, status, remark, create_by)
VALUES
(1, '梧桐里花园公寓', '滨河区',   '地铁2号线滨河路站 320m',   '滨河区明德路与长风路交叉口东100米', 2021, 2.80, 6, '0', '年轻白领优选社区，配备门禁与快递柜', 'admin'),
(2, '云栖湖畔社区',   '云湖新区', '地铁1号线云湖大道站 450m', '云湖新区云湖大道与康宁街交汇处',     2022, 3.20, 8, '0', '近CBD商务区，绿地率高',             'admin'),
(3, '南屿青年里',     '城西区',   '地铁5号线梧桐广场站 280m', '城西区银杏南路与清河路交汇处',       2019, 2.40, 5, '0', '性价比整租/合租公寓，商超齐全',     'admin'),
(4, '青枫雅苑',       '高新区',   '地铁1号线科教城站 500m',   '高新区科学大道与创新路交汇处',       2020, 2.50, 7, '0', '近高校与软件园，安静宜居',           'admin');

-- 5. 还原房源数据
INSERT INTO sr_house (house_id, community_id, landlord_id, landlord_name, title, building_no, room_no, layout, area, floor_info, orientation, rent_price, deposit_price, rent_type, tags, cover_url, gallery_urls, description, status, is_hot, view_count, create_by)
VALUES
(1, 1, 100, '林致远', '梧桐里·南向精装一居 近地铁2号线',   '3号楼', '1205', '1室1厅1卫',       48.50, '12/26层', '朝南',     2680.00, 2680.00, '整租', '近地铁,精装修,智能门锁,独立阳台',     '/images/smartrent/sr_room_01.png', '/images/smartrent/sr_room_01.png,/images/smartrent/sr_room_02.png', '采光通透，品牌家电齐全，配备密码指纹门锁与智能水电表，拎包即住。', '1', '1', 186, 'landlord1'),
(2, 2, 100, '林致远', '云栖湖畔·现代简约两居 落地窗全景',   '5号楼', '1802', '2室1厅1卫',       76.00, '18/32层', '东南',     3850.00, 3850.00, '整租', '落地窗,CBD通勤,民水民电,可养宠',      '/images/smartrent/sr_room_02.png', '/images/smartrent/sr_room_02.png,/images/smartrent/sr_room_03.png', '高层视野开阔，客厅配备投影与洗烘一体机，适合情侣或同事合住。',     '1', '1', 243, 'landlord1'),
(3, 1, 101, '周静宜', '梧桐里·暖木风开间 独享宽敞露台',     '1号楼', '0608', '1室0厅1卫',       36.00, '6/22层',  '朝南',     2150.00, 2150.00, '整租', '暖木风,露台,独立厨卫,包物业',         '/images/smartrent/sr_room_03.png', '/images/smartrent/sr_room_03.png,/images/smartrent/sr_room_01.png', '原木色系装修风格，配备定制储物柜与独立油烟机，安静不临街。',       '3', '1', 162, 'landlord2'),
(4, 3, 101, '周静宜', '南屿青年里·阳光主卧独卫 地铁口',     '2号楼', '0904', '3室1厅2卫(主卧)', 24.50, '9/18层',  '朝南',     1380.00, 1380.00, '合租', '独卫,近地铁,保洁含内,年轻室友',       '/images/smartrent/sr_room_04.png', '/images/smartrent/sr_room_04.png,/images/smartrent/sr_room_05.png', '室友均为周边上班族，公共区域每两周保洁一次，水电均摊透明。',       '1', '1', 129, 'landlord2'),
(5, 4, 100, '林致远', '青枫雅苑·清新两居室 软件园直达',     '6号楼', '1101', '2室2厅1卫',       82.00, '11/28层', '南北通透', 2980.00, 2980.00, '整租', '南北通透,近软件园,书房,千兆宽带',     '/images/smartrent/sr_room_05.png', '/images/smartrent/sr_room_05.png,/images/smartrent/sr_room_06.png', '次卧配备工学书桌，适合远程办公与毕业生合租，小区门口有多路公交。', '2', '0', 98,  'landlord1'),
(6, 2, 101, '周静宜', '云栖湖畔·轻奢LOFT复式 双层空间',     '8号楼', '2209', '1室2厅2卫',       58.00, '22/25层', '朝东',     4200.00, 4200.00, '整租', 'LOFT复式,智能家居,健身房,商圈旁',     '/images/smartrent/sr_room_06.png', '/images/smartrent/sr_room_06.png,/images/smartrent/sr_room_07.png', '层高4.8米，动静分区明确，楼下即精品咖啡馆与便利店。',             '3', '1', 215, 'landlord2'),
(7, 3, 100, '林致远', '南屿青年里·极简一居 独立厨房',       '4号楼', '0403', '1室1厅1卫',       42.00, '4/18层',  '西南',     1980.00, 1980.00, '整租', '极简风,可做饭,拎包入住,智能门锁',     '/images/smartrent/sr_room_07.png', '/images/smartrent/sr_room_07.png,/images/smartrent/sr_room_01.png', '刚完成全屋深度保洁与门锁电池检修，通风良好，适合长租。',           '1', '0', 87,  'landlord1'),
(8, 4, 101, '周静宜', '青枫雅苑·翻新一室一厅 空调检修中',   '2号楼', '0302', '1室1厅1卫',       45.00, '3/20层',  '朝南',     2280.00, 2280.00, '整租', '近地铁,新装修,独立阳台',              '/images/smartrent/sr_room_01.png', '/images/smartrent/sr_room_01.png',                                 '正在进行空调清洗与水管例行检修，预计本周内恢复上架。',             '4', '0', 41,  'landlord2');

-- 6. 还原收藏与站内消息
INSERT INTO sr_favorite (user_id, house_id) VALUES
(102, 1), (102, 2), (103, 4);

INSERT INTO sr_message (user_id, title, content, msg_type, is_read) VALUES
(102, '看房预约已确认', '您预约的「云栖湖畔·现代简约两居」看房单 BK20261221002 已被房东确认，请按时前往。', 'booking', '0'),
(102, '账单缴费提醒',   '您有 1 笔 2026-12 租金账单（¥2150.00）即将到期，请及时在「我的账单」中完成缴费。',   'bill',    '0'),
(100, '设备低电量告警', '「云栖湖畔 5号楼 1802」智能门锁电量降至 14%，请及时安排更换电池。',                 'alert',   '0');

-- 7. 还原看房预约与审批记录
INSERT INTO sr_booking (booking_id, booking_no, house_id, house_title, tenant_id, tenant_name, tenant_phone, landlord_id, visit_date, time_slot, note, status, audit_remark)
VALUES
(1, 'BK20261221001', 1, '梧桐里·南向精装一居 近地铁2号线', 102, '陈晓宇', '13900002001', 100, '2026-12-23', '14:00-16:00', '希望确认采光与物业费收取方式', '0', NULL),
(2, 'BK20261221002', 2, '云栖湖畔·现代简约两居 落地窗全景', 102, '陈晓宇', '13900002001', 100, '2026-12-22', '16:00-18:00', '两人合租，想看次卧尺寸',       '1', '已安排管家陪同看房，请提前10分钟到达'),
(3, 'BK20261221003', 5, '青枫雅苑·清新两居室 软件园直达',   103, '苏念',   '13900002002', 100, '2026-12-20', '10:00-12:00', '已看过房，考虑签约',           '2', '已完成实地看房，进入签约意向'),
(4, 'BK20261221004', 4, '南屿青年里·阳光主卧独卫 地铁口',   103, '苏念',   '13900002002', 101, '2026-12-19', '18:00-20:00', '晚间看房',                     '3', '该时段室友休息不便接待，请改约白天');

INSERT INTO sr_audit_record (target_type, target_id, action, auditor_id, auditor_name, opinion) VALUES
('booking', 2, 'approve',  1,   'admin',  '审核通过，已通知房东与租客'),
('booking', 3, 'complete', 100, '林致远', '已完成线下看房接待'),
('booking', 4, 'reject',   101, '周静宜', '时段冲突，建议改约 14:00-16:00');

-- 8. 还原租约合同
INSERT INTO sr_contract (contract_id, contract_no, house_id, house_title, tenant_id, tenant_name, tenant_phone, landlord_id, landlord_name, start_date, end_date, monthly_rent, deposit, pay_cycle, status, remark, create_by)
VALUES
(1, 'HT20260901001', 3, '梧桐里·暖木风开间 独享宽敞露台', 102, '陈晓宇', '13900002001', 101, '周静宜', '2026-09-01', '2027-08-31', 2150.00, 2150.00, '押一付一', '1', '民水民电，含物业费与基础宽带',           'admin'),
(2, 'HT20261015002', 6, '云栖湖畔·轻奢LOFT复式 双层空间', 103, '苏念',   '13900002002', 101, '周静宜', '2026-10-15', '2027-10-14', 4200.00, 4200.00, '押一付三', '1', '配备智能家居套装，到期前30天确认续租', 'admin');

-- 9. 还原租金/押金/水电账单
INSERT INTO sr_bill (bill_id, bill_no, contract_id, house_id, house_title, tenant_id, tenant_name, bill_type, bill_period, amount, due_date, pay_time, pay_method, status, remark)
VALUES
(1, 'BL202611001', 1, 3, '梧桐里·暖木风开间 独享宽敞露台', 102, '陈晓宇', '租金', '2026-11',     2150.00,  '2026-11-05', '2026-11-03 10:22:00', '微信支付', '1', '已按时缴清'),
(2, 'BL202612002', 1, 3, '梧桐里·暖木风开间 独享宽敞露台', 102, '陈晓宇', '租金', '2026-12',     2150.00,  '2026-12-25', NULL,                  NULL,       '0', '本期月租待支付'),
(3, 'BL202612003', 1, 3, '梧桐里·暖木风开间 独享宽敞露台', 102, '陈晓宇', '水电', '2026-11',     168.50,   '2026-12-10', '2026-12-08 19:40:00', '支付宝',   '1', '水12吨 + 电211度'),
(4, 'BL202610004', 2, 6, '云栖湖畔·轻奢LOFT复式 双层空间', 103, '苏念',   '押金', '签约押金',    4200.00,  '2026-10-15', '2026-10-15 14:05:00', '银行转账', '1', '托管押金'),
(5, 'BL202612005', 2, 6, '云栖湖畔·轻奢LOFT复式 双层空间', 103, '苏念',   '水电', '2026-11',     296.40,   '2026-12-15', NULL,                  NULL,       '2', '用电偏高，已逾期6天'),
(6, 'BL202612006', 2, 6, '云栖湖畔·轻奢LOFT复式 双层空间', 103, '苏念',   '租金', '2027-01至03', 12600.00, '2027-01-10', NULL,                  NULL,       '0', '下一季度租金账单');

-- 10. 还原报修与保洁工单
INSERT INTO sr_service_order (order_id, order_no, house_id, house_title, tenant_id, tenant_name, tenant_phone, service_type, urgency, expect_time, description, fee, assignee_name, handle_result, status)
VALUES
(1, 'WO20261220001', 3, '梧桐里·暖木风开间 独享宽敞露台', 102, '陈晓宇', '13900002001', '家电维修', '常规', '2026-12-22 14:00', '卧室空调制热时出风口有轻微异响，希望师傅检修。',   0.00,   '张师傅', NULL,                               '1'),
(2, 'WO20261221002', 6, '云栖湖畔·轻奢LOFT复式 双层空间', 103, '苏念',   '13900002002', '智能门锁', '紧急', '2026-12-21 19:00', '门锁指纹识别连续失败，密码可开，疑似电量不足。',   0.00,   NULL,     NULL,                               '0'),
(3, 'WO20261215003', 3, '梧桐里·暖木风开间 独享宽敞露台', 102, '陈晓宇', '13900002001', '日常保洁', '预约', '2026-12-16 10:00', '阳台与厨房油烟机基础清洁。',                       120.00, '李阿姨', '已完成清洁并拍照回传，租客验收满意', '2');

-- 11. 还原智能设备台账
INSERT INTO sr_device (device_id, device_code, device_name, device_type, house_id, house_title, location_desc, battery_pct, online_status, last_value, remark)
VALUES
(1, 'LK-1001', '智能门锁-梧桐里1205',   'smart_lock',     1, '梧桐里·南向精装一居 近地铁2号线', '入户门',     86,  '1', '86%',        '正常运行'),
(2, 'EM-1002', '智能电表-梧桐里1205',   'electric_meter', 1, '梧桐里·南向精装一居 近地铁2号线', '玄关强电箱', 100, '1', '12.4 kWh/日', '正常'),
(3, 'LK-2001', '智能门锁-云栖湖畔1802', 'smart_lock',     2, '云栖湖畔·现代简约两居 落地窗全景', '入户门',     14,  '1', '14%',        '电量低于20%，待更换电池'),
(4, 'WM-3001', '智能水表-梧桐里0608',   'water_meter',    3, '梧桐里·暖木风开间 独享宽敞露台',   '卫生间水井', 95,  '1', '3.1 吨/日',  '疑似异常用水'),
(5, 'EM-6001', '智能电表-云栖湖畔2209', 'electric_meter', 6, '云栖湖畔·轻奢LOFT复式 双层空间',   '一层配电箱', 100, '1', '34.8 kWh/日', '日用电超阈值'),
(6, 'LK-6002', '智能门锁-云栖湖畔2209', 'smart_lock',     6, '云栖湖畔·轻奢LOFT复式 双层空间',   '入户门',     18,  '0', '离线',       '心跳中断，待上门核查');

-- 12. 还原告警阈值规则
INSERT INTO sr_alert_rule (rule_id, rule_name, device_type, metric_name, compare_op, threshold_val, unit, severity, enabled, description)
VALUES
(1, '智能门锁低电量告警',   'smart_lock',     '电量',     '<', 20.00, '%',   '重要', '1', '门锁电量低于20%时触发更换电池提醒'),
(2, '智能电表日用电异常',   'electric_meter', '日用电量', '>', 30.00, 'kWh', '一般', '1', '单日用电量高于30kWh时触发排查'),
(3, '智能电表瞬时功率过载', 'electric_meter', '瞬时功率', '>', 4.50,  'kW',  '严重', '1', '瞬时功率高于4.5kW时触发安全告警'),
(4, '智能水表疑似漏水告警', 'water_meter',    '日用水量', '>', 2.50,  '吨',  '重要', '1', '单日用水量超过2.5吨时触发漏水核查');

-- 13. 还原设备监测数据与异常告警
INSERT INTO sr_device_data (device_id, device_name, house_id, house_title, device_type, metric_name, metric_value, unit, is_alert, alert_level, alert_msg, handle_status, handle_remark, report_time)
VALUES
(1, '智能门锁-梧桐里1205',   1, '梧桐里·南向精装一居 近地铁2号线', 'smart_lock',     '电量',     86.00, '%',   '0', NULL,   NULL,                                                     '0', NULL, CURRENT_TIMESTAMP - INTERVAL '1 hour'),
(2, '智能电表-梧桐里1205',   1, '梧桐里·南向精装一居 近地铁2号线', 'electric_meter', '日用电量', 12.40, 'kWh', '0', NULL,   NULL,                                                     '0', NULL, CURRENT_TIMESTAMP - INTERVAL '2 hour'),
(3, '智能门锁-云栖湖畔1802', 2, '云栖湖畔·现代简约两居 落地窗全景', 'smart_lock',     '电量',     14.00, '%',   '1', '重要', '智能门锁电量仅剩14%（阈值<20%），请尽快更换电池',         '1', NULL, CURRENT_TIMESTAMP - INTERVAL '40 minute'),
(4, '智能水表-梧桐里0608',   3, '梧桐里·暖木风开间 独享宽敞露台',   'water_meter',    '日用水量', 3.10,  '吨',  '1', '重要', '日用水量3.1吨（阈值>2.5吨），疑似存在长流水/漏水',       '1', NULL, CURRENT_TIMESTAMP - INTERVAL '3 hour'),
(5, '智能电表-云栖湖畔2209', 6, '云栖湖畔·轻奢LOFT复式 双层空间',   'electric_meter', '日用电量', 34.80, 'kWh', '1', '一般', '日用电量34.8kWh（阈值>30kWh），建议提醒租客核查大功率电器', '1', NULL, CURRENT_TIMESTAMP - INTERVAL '5 hour'),
(6, '智能门锁-云栖湖畔2209', 6, '云栖湖畔·轻奢LOFT复式 双层空间',   'smart_lock',     '电量',     18.00, '%',   '1', '严重', '门锁电量18%且已离线，需紧急上门核验',                     '2', '已电话联系租客确认密码可正常开启，安排师傅晚间更换', CURRENT_TIMESTAMP - INTERVAL '1 day'),
(2, '智能电表-梧桐里1205',   1, '梧桐里·南向精装一居 近地铁2号线', 'electric_meter', '瞬时功率', 1.85,  'kW',  '0', NULL,   NULL,                                                     '0', NULL, CURRENT_TIMESTAMP - INTERVAL '10 minute'),
(4, '智能水表-梧桐里0608',   3, '梧桐里·暖木风开间 独享宽敞露台',   'water_meter',    '日用水量', 0.42,  '吨',  '0', NULL,   NULL,                                                     '0', NULL, CURRENT_TIMESTAMP - INTERVAL '2 day');

-- 14. 还原 AI 欢迎演示记录
INSERT INTO ai_message (conversation_id, user_id, role, content) VALUES
('demo-welcome', 1, 'assistant', '你好，我是 SmartRent 智能助手。我可以帮您筛选空置房源、查询看房预约与待办工单、查看租金账单与水电门锁异常告警，也可以解答合同签约、押金退还与报修流程问题。');

-- 15. 对齐全部 SmartRent 业务表自增序列（防止后续新增主键冲突）
SELECT setval(pg_get_serial_sequence('sr_community',     'community_id'), COALESCE((SELECT MAX(community_id) FROM sr_community),     0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_house',         'house_id'),     COALESCE((SELECT MAX(house_id)     FROM sr_house),         0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_favorite',      'favorite_id'),  COALESCE((SELECT MAX(favorite_id)  FROM sr_favorite),      0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_message',       'message_id'),   COALESCE((SELECT MAX(message_id)   FROM sr_message),       0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_booking',       'booking_id'),   COALESCE((SELECT MAX(booking_id)   FROM sr_booking),       0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_audit_record',  'record_id'),    COALESCE((SELECT MAX(record_id)    FROM sr_audit_record),  0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_contract',      'contract_id'),  COALESCE((SELECT MAX(contract_id)  FROM sr_contract),      0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_bill',          'bill_id'),      COALESCE((SELECT MAX(bill_id)      FROM sr_bill),          0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_service_order', 'order_id'),     COALESCE((SELECT MAX(order_id)     FROM sr_service_order), 0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_device',        'device_id'),    COALESCE((SELECT MAX(device_id)    FROM sr_device),        0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_alert_rule',    'rule_id'),      COALESCE((SELECT MAX(rule_id)      FROM sr_alert_rule),    0) + 1, false);
SELECT setval(pg_get_serial_sequence('sr_device_data',   'data_id'),      COALESCE((SELECT MAX(data_id)      FROM sr_device_data),   0) + 1, false);
SELECT setval(pg_get_serial_sequence('ai_message',       'id'),           COALESCE((SELECT MAX(id)           FROM ai_message),       0) + 1, false);

COMMIT;
