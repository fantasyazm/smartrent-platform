package com.smartrent.rental.mapper;

import java.util.List;
import org.apache.ibatis.annotations.Param;
import com.smartrent.rental.domain.SrCommunity;
import com.smartrent.rental.domain.SrFavorite;
import com.smartrent.rental.domain.SrHouse;
import com.smartrent.rental.domain.SrMessage;

/**
 * 小区、房源、收藏与站内消息 Mapper
 */
public interface SrHouseMapper
{
    List<SrCommunity> selectCommunityList(SrCommunity query);
    SrCommunity selectCommunityById(Long communityId);
    int insertCommunity(SrCommunity community);
    int updateCommunity(SrCommunity community);
    int deleteCommunityById(Long communityId);

    List<SrHouse> selectHouseList(SrHouse query);
    List<SrHouse> selectHotHouses();
    SrHouse selectHouseById(Long houseId);
    int insertHouse(SrHouse house);
    int updateHouse(SrHouse house);
    int updateHouseStatus(@Param("houseId") Long houseId, @Param("status") String status);
    int incrementViewCount(Long houseId);
    int deleteHouseById(Long houseId);

    List<SrHouse> selectFavoriteHousesByUser(Long userId);
    SrFavorite selectFavorite(@Param("userId") Long userId, @Param("houseId") Long houseId);
    int insertFavorite(SrFavorite fav);
    int deleteFavorite(@Param("userId") Long userId, @Param("houseId") Long houseId);

    List<SrMessage> selectMessageList(@Param("userId") Long userId);
    int countUnreadMessages(@Param("userId") Long userId);
    int insertMessage(SrMessage msg);
    int markMessageRead(@Param("messageId") Long messageId, @Param("userId") Long userId);
    int markAllMessagesRead(@Param("userId") Long userId);
}
