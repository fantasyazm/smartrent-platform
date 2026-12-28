package com.smartrent.rental.controller;

import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import com.smartrent.common.core.domain.AjaxResult;
import com.smartrent.rental.domain.SrCommunity;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.service.SrRedisService;
import com.smartrent.rental.service.SrRentalService;

/**
 * 租客门户公开只读接口（免登录访问，用于首页浏览与 Redis 热点房源演示）
 */
@RestController
@RequestMapping("/portal/public")
public class PortalPublicController
{
    @Autowired
    private SrRentalService rentalService;

    @Autowired
    private SrRedisService redisService;

    @GetMapping("/communities")
    public AjaxResult communities()
    {
        SrCommunity q = new SrCommunity();
        q.setStatus("0");
        return AjaxResult.success(rentalService.listCommunities(q));
    }

    @GetMapping("/houses/hot")
    public AjaxResult hotHouses()
    {
        return AjaxResult.success(rentalService.listHotHousesCached());
    }

    @GetMapping("/houses")
    public AjaxResult houses(SrHouse query)
    {
        // 门户仅展示空置上架/预约中/已出租的真实房源
        return AjaxResult.success(rentalService.listHouses(query));
    }

    @GetMapping("/houses/{houseId}")
    public AjaxResult houseDetail(@PathVariable Long houseId)
    {
        SrHouse h = rentalService.getHouseCached(houseId, true);
        if (h == null) return AjaxResult.error("房源不存在");
        return AjaxResult.success(h);
    }

    @GetMapping("/summary")
    public AjaxResult summary()
    {
        Map<String, Object> stats = rentalService.getDashboardStatsCached();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("overview", stats.get("overview"));
        res.put("fromCache", stats.get("fromCache"));
        res.put("redisDatabase", 1);
        res.put("redisKeys", redisService.getRedisSummary().get("activeKeys"));
        return AjaxResult.success(res);
    }
}
