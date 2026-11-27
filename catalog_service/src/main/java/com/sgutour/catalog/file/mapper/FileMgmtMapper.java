package com.sgutour.catalog.file.mapper;

import com.sgutour.catalog.file.dto.FileInfo;
import com.sgutour.catalog.file.entity.FileMgmt;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface FileMgmtMapper {

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "ownerId", ignore = true)
    @Mapping(target = "avatarOwnerId", ignore = true)
    @Mapping(target = "tourId", ignore = true)
    @Mapping(target = "locationId", ignore = true)
    FileMgmt toFileMgmt(FileInfo fileInfo);
}
