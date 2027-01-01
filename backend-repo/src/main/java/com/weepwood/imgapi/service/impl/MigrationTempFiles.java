package com.weepwood.imgapi.service.impl;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** Private spool, never follows a pre-existing final symlink or repairs an unknown directory. */
final class MigrationTempFiles {
    private static final Set<PosixFilePermission> DIRECTORY_MODE=PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_MODE=PosixFilePermissions.fromString("rw-------");
    private MigrationTempFiles(){}
    static Path directory(){
        return Path.of(System.getProperty("java.io.tmpdir"),"mrr-oss-migration-private").toAbsolutePath().normalize();
    }
    static final class UnsafeDirectory extends IOException {
        UnsafeDirectory(){super("Migration temporary directory is unsafe");}
    }
    private static UserPrincipal currentUser(Path directory)throws IOException{
        return directory.getFileSystem().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
    }
    private static List<AclEntry> ownerAcl(UserPrincipal owner){
        return List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class))
                .setFlags(AclEntryFlag.FILE_INHERIT,AclEntryFlag.DIRECTORY_INHERIT).build());
    }
    private static FileAttribute<List<AclEntry>> aclAttribute(List<AclEntry> acl){
        return new FileAttribute<>(){
            public String name(){return "acl:acl";}
            public List<AclEntry> value(){return acl;}
        };
    }
    static void ensure(Path directory)throws IOException{
        var store=Files.getFileStore(directory.getParent());
        var owner=currentUser(directory);
        boolean posix=store.supportsFileAttributeView(PosixFileAttributeView.class);
        boolean acl=store.supportsFileAttributeView(AclFileAttributeView.class);
        if(!posix&&!acl)throw new UnsafeDirectory();
        try{
            if(posix)Files.createDirectory(directory,PosixFilePermissions.asFileAttribute(DIRECTORY_MODE));
            else Files.createDirectory(directory,aclAttribute(ownerAcl(owner)));
        }catch(FileAlreadyExistsException ignored){}
        validate(directory);
    }
    static void validate(Path directory)throws IOException{
        if(!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS))throw new UnsafeDirectory();
        var owner=currentUser(directory);
        if(!owner.equals(Files.getOwner(directory,LinkOption.NOFOLLOW_LINKS)))throw new UnsafeDirectory();
        var posix=Files.getFileAttributeView(directory,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(posix!=null){
            if(!DIRECTORY_MODE.equals(posix.readAttributes().permissions()))throw new UnsafeDirectory();
            return;
        }
        var acl=Files.getFileAttributeView(directory,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(acl==null||acl.getAcl().stream().anyMatch(entry->entry.type()==AclEntryType.ALLOW&&!entry.principal().equals(owner)))
            throw new UnsafeDirectory();
    }
    static Path create(Path directory,String prefix,String suffix)throws IOException{
        ensure(directory);
        var posix=Files.getFileAttributeView(directory,PosixFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(posix!=null)return Files.createTempFile(directory,prefix,suffix,PosixFilePermissions.asFileAttribute(FILE_MODE));
        var owner=currentUser(directory);
        var entry=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                .setPermissions(EnumSet.allOf(AclEntryPermission.class)).build();
        Path file=Files.createTempFile(directory,prefix,suffix,aclAttribute(List.of(entry)));
        try{
            var view=Files.getFileAttributeView(file,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
            if(view==null||!owner.equals(view.getOwner())||view.getAcl().stream().anyMatch(a->a.type()==AclEntryType.ALLOW&&!owner.equals(a.principal())))
                throw new UnsafeDirectory();
            return file;
        }catch(IOException|RuntimeException unsafe){
            try{Files.deleteIfExists(file);}catch(IOException ignored){}
            throw unsafe;
        }
    }
}
