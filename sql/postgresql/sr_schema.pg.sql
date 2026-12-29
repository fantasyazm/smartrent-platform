-- SmartRent 智慧租房与房源运维管理平台 —— PostgreSQL 18 业务表结构
-- 包含 12 张核心业务表 + 1 张 AI 对话历史表

-- 1. 小区/楼栋台账
CREATE TABLE IF NOT EXISTS sr_community (
    community_id    BIGSERIAL PRIMARY KEY,
    name            VARCHAR(100) NOT NULL,
    district        VARCHAR(60) NOT NULL,
    subway_line     VARCHAR(100),
    address         VARCHAR(255) NOT NULL,
    build_year      INT,
    property_fee    NUMERIC(10, 2) DEFAULT 0.00,
    total_buildings INT DEFAULT 1,
    status          CHAR(1) DEFAULT '0',
    remark          VARCHAR(500),
    create_by       VARCHAR(64) DEFAULT '',
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       VARCHAR(64) DEFAULT '',
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sr_community IS '小区与楼栋基础信息表';

-- 2. 房源台账
CREATE TABLE IF NOT EXISTS sr_house (
    house_id        BIGSERIAL PRIMARY KEY,
    community_id    BIGINT NOT NULL REFERENCES sr_community(community_id),
    landlord_id     BIGINT NOT NULL,
    landlord_name   VARCHAR(64) DEFAULT '',
    title           VARCHAR(120) NOT NULL,
    building_no     VARCHAR(40) NOT NULL,
    room_no         VARCHAR(40) NOT NULL,
    layout          VARCHAR(40) NOT NULL,
    area            NUMERIC(8, 2) NOT NULL,
    floor_info      VARCHAR(40),
    orientation     VARCHAR(30),
    rent_price      NUMERIC(10, 2) NOT NULL,
    deposit_price   NUMERIC(10, 2) NOT NULL,
    rent_type       VARCHAR(20) DEFAULT '整租',
    tags            VARCHAR(255),
    cover_url       VARCHAR(255),
    gallery_urls    TEXT,
    description     TEXT,
    status          CHAR(1) DEFAULT '1', -- 0待审核 1空置上架 2预约中 3已出租 4维护中
    is_hot          CHAR(1) DEFAULT '0', -- 1热门精选
    view_count      INT DEFAULT 0,
    create_by       VARCHAR(64) DEFAULT '',
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_by       VARCHAR(64) DEFAULT '',
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sr_house_community ON sr_house(community_id);
CREATE INDEX IF NOT EXISTS idx_sr_house_status ON sr_house(status);
COMMENT ON TABLE sr_house IS '房源信息与房态台账表';

-- 3. 租客收藏表
CREATE TABLE IF NOT EXISTS sr_favorite (
    favorite_id     BIGSERIAL PRIMARY KEY,
    user_id         BIGINT NOT NULL,
    house_id        BIGINT NOT NULL REFERENCES sr_house(house_id) ON DELETE CASCADE,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_sr_fav_user_house UNIQUE (user_id, house_id)
);
COMMENT ON TABLE sr_favorite IS '租客房源收藏表';

-- 4. 站内消息表
CREATE TABLE IF NOT EXISTS sr_message (
    message_id      BIGSERIAL PRIMARY KEY,
    user_id         BIGINT NOT NULL,
    title           VARCHAR(120) NOT NULL,
    content         TEXT NOT NULL,
    msg_type        VARCHAR(30) DEFAULT 'system', -- system/booking/bill/alert/order
    is_read         CHAR(1) DEFAULT '0', -- 0未读 1已读
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sr_msg_user ON sr_message(user_id);
COMMENT ON TABLE sr_message IS '站内消息与业务通知表';

-- 5. 看房预约单
CREATE TABLE IF NOT EXISTS sr_booking (
    booking_id      BIGSERIAL PRIMARY KEY,
    booking_no      VARCHAR(40) NOT NULL UNIQUE,
    house_id        BIGINT NOT NULL REFERENCES sr_house(house_id),
    house_title     VARCHAR(120),
    tenant_id       BIGINT NOT NULL,
    tenant_name     VARCHAR(64) NOT NULL,
    tenant_phone    VARCHAR(30) NOT NULL,
    landlord_id     BIGINT NOT NULL,
    visit_date      VARCHAR(20) NOT NULL,
    time_slot       VARCHAR(30) NOT NULL,
    note            VARCHAR(300),
    status          CHAR(1) DEFAULT '0', -- 0待审批 1已确认 2已完成 3已驳回 4已取消
    audit_remark    VARCHAR(300),
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sr_booking_house_slot ON sr_booking(house_id, visit_date, time_slot);
-- 数据库层活跃预约时段部分唯一索引兜底：防止 Redis 锁过期或重启后并发双写同一时段
CREATE UNIQUE INDEX IF NOT EXISTS uk_sr_booking_active_slot
    ON sr_booking(house_id, visit_date, time_slot)
    WHERE status IN ('0', '1');
COMMENT ON TABLE sr_booking IS '看房预约单表';

-- 6. 审批流转记录表（房源上架 / 看房预约）
CREATE TABLE IF NOT EXISTS sr_audit_record (
    record_id       BIGSERIAL PRIMARY KEY,
    target_type     VARCHAR(20) NOT NULL, -- house / booking
    target_id       BIGINT NOT NULL,
    action          VARCHAR(30) NOT NULL, -- approve / reject / complete / submit
    auditor_id      BIGINT,
    auditor_name    VARCHAR(64),
    opinion         VARCHAR(300),
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sr_audit_target ON sr_audit_record(target_type, target_id);
COMMENT ON TABLE sr_audit_record IS '房源与预约审批记录表';

-- 7. 租约合同表
CREATE TABLE IF NOT EXISTS sr_contract (
    contract_id     BIGSERIAL PRIMARY KEY,
    contract_no     VARCHAR(40) NOT NULL UNIQUE,
    house_id        BIGINT NOT NULL REFERENCES sr_house(house_id),
    house_title     VARCHAR(120),
    tenant_id       BIGINT NOT NULL,
    tenant_name     VARCHAR(64) NOT NULL,
    tenant_phone    VARCHAR(30),
    landlord_id     BIGINT NOT NULL,
    landlord_name   VARCHAR(64),
    start_date      DATE NOT NULL,
    end_date        DATE NOT NULL,
    monthly_rent    NUMERIC(10, 2) NOT NULL,
    deposit         NUMERIC(10, 2) NOT NULL,
    pay_cycle       VARCHAR(20) DEFAULT '押一付三',
    status          CHAR(1) DEFAULT '1', -- 0待生效 1履行中 2已到期 3已退租
    sign_time       TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    remark          VARCHAR(500),
    create_by       VARCHAR(64) DEFAULT '',
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sr_contract IS '租约合同台账表';

-- 8. 租金/押金/水电账单表
CREATE TABLE IF NOT EXISTS sr_bill (
    bill_id         BIGSERIAL PRIMARY KEY,
    bill_no         VARCHAR(40) NOT NULL UNIQUE,
    contract_id     BIGINT REFERENCES sr_contract(contract_id),
    house_id        BIGINT NOT NULL REFERENCES sr_house(house_id),
    house_title     VARCHAR(120),
    tenant_id       BIGINT NOT NULL,
    tenant_name     VARCHAR(64),
    bill_type       VARCHAR(20) NOT NULL, -- 租金 / 押金 / 水电 / 维修
    bill_period     VARCHAR(30) NOT NULL,
    amount          NUMERIC(10, 2) NOT NULL,
    due_date        DATE NOT NULL,
    pay_time        TIMESTAMP,
    pay_method      VARCHAR(30),
    status          CHAR(1) DEFAULT '0', -- 0待支付 1已支付 2已逾期 3已作废
    remark          VARCHAR(300),
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sr_bill IS '租金、押金与水电账单表';

-- 9. 报修与保洁服务工单表
CREATE TABLE IF NOT EXISTS sr_service_order (
    order_id        BIGSERIAL PRIMARY KEY,
    order_no        VARCHAR(40) NOT NULL UNIQUE,
    house_id        BIGINT REFERENCES sr_house(house_id),
    house_title     VARCHAR(120),
    tenant_id       BIGINT NOT NULL,
    tenant_name     VARCHAR(64) NOT NULL,
    tenant_phone    VARCHAR(30),
    service_type    VARCHAR(30) NOT NULL, -- 家电维修 / 水电管道 / 智能门锁 / 日常保洁 / 深度除螨 / 宽带网络 / 搬家协助
    urgency         VARCHAR(20) DEFAULT '常规', -- 紧急 / 常规 / 预约
    expect_time     VARCHAR(40),
    description     TEXT NOT NULL,
    fee             NUMERIC(10, 2) DEFAULT 0.00,
    assignee_name   VARCHAR(64),
    handle_result   VARCHAR(500),
    status          CHAR(1) DEFAULT '0', -- 0待接单 1处理中 2已完成 3已取消
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    update_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sr_service_order IS '保洁与报修服务工单表';

-- 10. 智能水电/门锁设备台账
CREATE TABLE IF NOT EXISTS sr_device (
    device_id       BIGSERIAL PRIMARY KEY,
    device_code     VARCHAR(50) NOT NULL UNIQUE,
    device_name     VARCHAR(100) NOT NULL,
    device_type     VARCHAR(30) NOT NULL, -- electric_meter / water_meter / smart_lock
    house_id        BIGINT NOT NULL REFERENCES sr_house(house_id),
    house_title     VARCHAR(120),
    location_desc   VARCHAR(100),
    battery_pct     INT DEFAULT 100,
    online_status   CHAR(1) DEFAULT '1', -- 1在线 0离线
    last_value      VARCHAR(50),
    last_report_time TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    remark          VARCHAR(300),
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sr_device IS '智能电表/水表/门锁设备台账表';

-- 11. 告警阈值规则表
CREATE TABLE IF NOT EXISTS sr_alert_rule (
    rule_id         BIGSERIAL PRIMARY KEY,
    rule_name       VARCHAR(100) NOT NULL,
    device_type     VARCHAR(30) NOT NULL, -- electric_meter / water_meter / smart_lock
    metric_name     VARCHAR(50) NOT NULL, -- 电量 / 瞬时功率 / 日用电量 / 日用水量 / 离线时长
    compare_op      VARCHAR(10) NOT NULL, -- < / > / >= / <=
    threshold_val   NUMERIC(10, 2) NOT NULL,
    unit            VARCHAR(20),
    severity        VARCHAR(20) DEFAULT '一般', -- 严重 / 重要 / 一般
    enabled         CHAR(1) DEFAULT '1', -- 1启用 0停用
    description     VARCHAR(300),
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
COMMENT ON TABLE sr_alert_rule IS '智能设备监测告警阈值规则表';

-- 12. 设备监测数据与告警记录表
CREATE TABLE IF NOT EXISTS sr_device_data (
    data_id         BIGSERIAL PRIMARY KEY,
    device_id       BIGINT NOT NULL REFERENCES sr_device(device_id) ON DELETE CASCADE,
    device_name     VARCHAR(100),
    house_id        BIGINT,
    house_title     VARCHAR(120),
    device_type     VARCHAR(30),
    metric_name     VARCHAR(50) NOT NULL,
    metric_value    NUMERIC(12, 2) NOT NULL,
    unit            VARCHAR(20),
    is_alert        CHAR(1) DEFAULT '0', -- 0正常 1告警
    alert_level     VARCHAR(20),
    alert_msg       VARCHAR(300),
    handle_status   CHAR(1) DEFAULT '0', -- 0无需处理 1待处理 2已处理
    handle_remark   VARCHAR(300),
    report_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_sr_device_data_alert ON sr_device_data(is_alert, handle_status);
COMMENT ON TABLE sr_device_data IS '智能设备监测上报与异常告警表';

-- 13. AI 对话历史表
CREATE TABLE IF NOT EXISTS ai_message (
    id              BIGSERIAL PRIMARY KEY,
    conversation_id VARCHAR(64) NOT NULL,
    user_id         BIGINT,
    role            VARCHAR(20) NOT NULL, -- user / assistant / system
    content         TEXT NOT NULL,
    tool_calls      TEXT,
    create_time     TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_ai_message_conv ON ai_message(conversation_id, id);
CREATE INDEX IF NOT EXISTS idx_ai_message_user_conv ON ai_message(user_id, conversation_id, id);
COMMENT ON TABLE ai_message IS 'AI 智能助手会话历史表';
