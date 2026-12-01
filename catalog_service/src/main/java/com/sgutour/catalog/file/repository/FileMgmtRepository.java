package com.sgutour.catalog.file.repository;

import com.sgutour.catalog.file.entity.FileMgmt;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface FileMgmtRepository extends JpaRepository<FileMgmt, String> {
    Optional<FileMgmt> findByAvatarOwnerId(String ownerId);
    List<FileMgmt> findByTourId(String tourId);
    List<FileMgmt> findByTourIdInOrderByIdAsc(List<String> tourIds);
    List<FileMgmt> findByTourIdAndUrlIn(String tourId, List<String> urls);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from FileMgmt f where f.path=:path or f.url=:url order by f.id")
    List<FileMgmt> lockAssetReferences(@Param("path") String path, @Param("url") String url);

    Page<FileMgmt> findByTourIdAndOwnerIdAndLocationIdIsNullAndAvatarOwnerIdIsNull(String tourId, String ownerId, Pageable page);
    long countByTourIdAndOwnerIdAndLocationIdIsNullAndAvatarOwnerIdIsNull(String tourId, String ownerId);
    List<FileMgmt> findByLocationId(Integer locationId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from FileMgmt f where f.id=:id")
    Optional<FileMgmt> lockById(@Param("id") String id);
}
