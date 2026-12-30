package com.smartrent.ai.service;

import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import com.alibaba.fastjson2.JSON;
import com.smartrent.rental.domain.*;
import com.smartrent.rental.service.SrRentalService;

/**
 * SmartRent AI 助手业务工具集合（Spring AI @Tool 注解方式）
 * 包含 6 个真实数据库查询工具 + 1 个轻量本地 Markdown 知识库检索工具
 */
@Component
public class SrAiTools
{
    private static final Logger log = LoggerFactory.getLogger(SrAiTools.class);
    private static final Pattern SECTION_SPLIT_PATTERN = Pattern.compile("(?=##\\s+)");
    private static final Pattern TOKEN_SPLIT_PATTERN = Pattern.compile("[\\s,，。？?、]+");

    private record KnowledgeSection(String formatted, String lowerContent) {}

    private record KnowledgeSnapshot(String signature, List<KnowledgeSection> sections) {}

    private volatile KnowledgeSnapshot cachedKnowledge;

    @Autowired
    private SrRentalService rentalService;

    @Value("${smartrent.knowledge-dir:../docs/knowledge}")
    private String knowledgeDir;

    @Tool(description = "按条件筛选可租房源。参数 district(行政区如滨河区/云湖新区/城西区/高新区)、maxPrice(最高月租预算元)、layout(户型关键词如1室/2室)、rentType(整租或合租)、keyword(标题/小区/标签关键词)，均可为空。")
    public String searchAvailableHouses(String district, BigDecimal maxPrice, String layout, String rentType, String keyword)
    {
        log.info("AI Tool searchAvailableHouses: district={}, maxPrice={}, layout={}, rentType={}, keyword={}",
                district, maxPrice, layout, rentType, keyword);
        try
        {
            SrHouse q = new SrHouse();
            q.setDistrict(blankToNull(district));
            q.setMaxPrice(maxPrice);
            q.setLayout(blankToNull(layout));
            q.setRentType(blankToNull(rentType));
            q.setKeyword(blankToNull(keyword));
            q.setStatus("1"); // 优先查空置上架房源
            List<SrHouse> list = rentalService.listHouses(q);
            return JSON.toJSONString(list);
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    @Tool(description = "查询指定房源ID的详细信息（含小区、地铁、价格、面积、房态、设施描述、浏览量）。")
    public String getHouseDetail(Long houseId)
    {
        log.info("AI Tool getHouseDetail: houseId={}", houseId);
        try
        {
            SrHouse h = rentalService.getHouseCached(houseId, false);
            return h == null ? "{\"message\":\"未找到该房源\"}" : JSON.toJSONString(h);
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    @Tool(description = "查询待处理的看房预约单或保洁/报修工单。参数 type 可传 booking(看房预约)、order(报修保洁工单) 或 all(全部)。")
    public String queryPendingBookingsAndOrders(String type)
    {
        log.info("AI Tool queryPendingBookingsAndOrders: type={}", type);
        try
        {
            Map<String, Object> result = new LinkedHashMap<>();
            if (type == null || type.isBlank() || "all".equalsIgnoreCase(type) || "booking".equalsIgnoreCase(type))
            {
                SrBooking bq = new SrBooking();
                bq.setStatus("0");
                result.put("pendingBookings", rentalService.listBookings(bq));
            }
            if (type == null || type.isBlank() || "all".equalsIgnoreCase(type) || "order".equalsIgnoreCase(type))
            {
                SrServiceOrder oq = new SrServiceOrder();
                result.put("serviceOrders", rentalService.listOrders(oq));
            }
            return JSON.toJSONString(result);
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    @Tool(description = "查询租约合同与租金/水电/押金账单汇总。参数 tenantName(租客姓名关键词，可空)、billStatus(0待支付 1已支付 2已逾期，可空)。")
    public String queryContractAndBillSummary(String tenantName, String billStatus)
    {
        log.info("AI Tool queryContractAndBillSummary: tenantName={}, billStatus={}", tenantName, billStatus);
        try
        {
            SrContract cq = new SrContract();
            cq.setTenantName(blankToNull(tenantName));
            SrBill bq = new SrBill();
            bq.setTenantName(blankToNull(tenantName));
            bq.setStatus(blankToNull(billStatus));
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("contracts", rentalService.listContracts(cq));
            res.put("bills", rentalService.listBills(bq));
            return JSON.toJSONString(res);
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    @Tool(description = "查询智能水表、电表、门锁设备的异常告警记录。参数 handleStatus(1待处理 2已处理，可空)、deviceType(smart_lock/electric_meter/water_meter，可空)。")
    public String queryDeviceAlerts(String handleStatus, String deviceType)
    {
        log.info("AI Tool queryDeviceAlerts: handleStatus={}, deviceType={}", handleStatus, deviceType);
        try
        {
            SrDeviceData q = new SrDeviceData();
            q.setIsAlert("1");
            q.setHandleStatus(blankToNull(handleStatus));
            q.setDeviceType(blankToNull(deviceType));
            return JSON.toJSONString(rentalService.listDeviceData(q));
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    @Tool(description = "获取平台整体运营概览统计（房源总数、空置数、已出租数、出租率、待审批预约、在租合同、未处理告警、已收/待收账单金额等）。")
    public String getPlatformOverviewStats()
    {
        log.info("AI Tool getPlatformOverviewStats");
        try
        {
            return JSON.toJSONString(rentalService.getDashboardStatsCached());
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    @Tool(description = "检索平台本地租房政策与规范知识库（涵盖合同签约、押金退还、违约金、水电计费、看房预约流程、Redis防重说明、报修响应时效SLA、智能设备告警阈值）。参数 keyword 为检索关键词。")
    public String searchRentalPolicyDocs(String keyword)
    {
        log.info("AI Tool searchRentalPolicyDocs: keyword={}", keyword);
        try
        {
            List<KnowledgeSection> sections = loadKnowledgeSections();
            if (sections.isEmpty())
            {
                return "{\"message\":\"未找到知识库文档，请检查配置路径 smartrent.knowledge-dir 或 classpath:knowledge/*.md\"}";
            }
            String kw = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);
            List<String> tokens = Collections.emptyList();
            if (!kw.isEmpty())
            {
                String[] rawTokens = TOKEN_SPLIT_PATTERN.split(kw);
                tokens = new ArrayList<>(rawTokens.length);
                for (String token : rawTokens)
                {
                    if (token.length() >= 2)
                    {
                        tokens.add(token);
                    }
                }
            }
            List<String> matched = new ArrayList<>(4);
            for (KnowledgeSection sec : sections)
            {
                boolean hit = kw.isEmpty() || sec.lowerContent().contains(kw);
                if (!hit && !tokens.isEmpty())
                {
                    for (String token : tokens)
                    {
                        if (sec.lowerContent().contains(token))
                        {
                            hit = true;
                            break;
                        }
                    }
                }
                if (hit)
                {
                    matched.add(sec.formatted());
                    if (matched.size() == 4)
                    {
                        break;
                    }
                }
            }
            if (matched.isEmpty())
            {
                return "{\"message\":\"未匹配到包含关键词的政策段落，请换一个词重试（如：押金、退租、预约、报修、告警）\"}";
            }
            return String.join("\n\n---\n\n", matched);
        }
        catch (Exception e)
        {
            return "{\"error\":\"" + e.getMessage() + "\"}";
        }
    }

    /**
     * 按配置路径 -> 常见相对路径 -> classpath:knowledge/*.md 顺序加载并预切分知识库文档，
     * 通过文件 mtime/size 签名缓存避免每次检索重复磁盘读取、正则切分与小写化，同时支持文档热更新。
     */
    private List<KnowledgeSection> loadKnowledgeSections() throws Exception
    {
        List<Path> candidates = new ArrayList<>(6);
        if (knowledgeDir != null && !knowledgeDir.isBlank())
        {
            candidates.add(Paths.get(knowledgeDir));
        }
        candidates.add(Paths.get("./docs/knowledge"));
        candidates.add(Paths.get("../docs/knowledge"));
        candidates.add(Paths.get("../../docs/knowledge"));
        candidates.add(Paths.get("../../../docs/knowledge"));
        candidates.add(Paths.get("smartrent-platform/docs/knowledge"));

        for (Path dir : candidates)
        {
            if (Files.isDirectory(dir))
            {
                List<Path> mdFiles;
                try (Stream<Path> paths = Files.list(dir))
                {
                    mdFiles = paths.filter(p -> p.toString().endsWith(".md")).sorted().toList();
                }
                if (!mdFiles.isEmpty())
                {
                    StringBuilder sigBuilder = new StringBuilder(dir.toAbsolutePath().normalize().toString());
                    for (Path p : mdFiles)
                    {
                        sigBuilder.append('|').append(p.getFileName())
                                .append(':').append(Files.getLastModifiedTime(p).toMillis())
                                .append(':').append(Files.size(p));
                    }
                    String signature = sigBuilder.toString();
                    KnowledgeSnapshot snap = cachedKnowledge;
                    if (snap != null && signature.equals(snap.signature()))
                    {
                        return snap.sections();
                    }
                    List<KnowledgeSection> parsed = new ArrayList<>();
                    for (Path p : mdFiles)
                    {
                        appendDocumentSections(parsed, p.getFileName().toString(),
                                Files.readString(p, StandardCharsets.UTF_8));
                    }
                    List<KnowledgeSection> immutable = List.copyOf(parsed);
                    cachedKnowledge = new KnowledgeSnapshot(signature, immutable);
                    return immutable;
                }
            }
        }

        // classpath 兜底加载（适合打包为独立 jar 换机运行）
        String cpSig = "classpath:knowledge/*.md";
        KnowledgeSnapshot snap = cachedKnowledge;
        if (snap != null && cpSig.equals(snap.signature()))
        {
            return snap.sections();
        }
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] resources = resolver.getResources("classpath*:knowledge/*.md");
        Arrays.sort(resources, Comparator.comparing(r -> r.getFilename() == null ? "" : r.getFilename()));
        List<KnowledgeSection> parsed = new ArrayList<>();
        for (Resource res : resources)
        {
            if (res.isReadable())
            {
                try (InputStream in = res.getInputStream())
                {
                    appendDocumentSections(parsed, res.getFilename(),
                            new String(in.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
        }
        List<KnowledgeSection> immutable = List.copyOf(parsed);
        cachedKnowledge = new KnowledgeSnapshot(cpSig, immutable);
        return immutable;
    }

    private static void appendDocumentSections(List<KnowledgeSection> target, String fileName, String raw)
    {
        String[] parts = SECTION_SPLIT_PATTERN.split(raw);
        for (String sec : parts)
        {
            String trimmed = sec.trim();
            if (!trimmed.isEmpty())
            {
                target.add(new KnowledgeSection("【" + fileName + "】\n" + trimmed, trimmed.toLowerCase(Locale.ROOT)));
            }
        }
    }

    private String blankToNull(String s)
    {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
