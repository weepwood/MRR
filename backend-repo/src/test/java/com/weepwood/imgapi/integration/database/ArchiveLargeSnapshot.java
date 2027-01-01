package com.weepwood.imgapi.integration.database;

import com.weepwood.imgapi.service.ImageContentService.ImageContent;
import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.util.HexFormat;

/** Bounded test-only local POSIX snapshot. No writable descriptor or pathname survives publication. */
final class ArchiveLargeSnapshot implements AutoCloseable {
    static final int BUFFER=64*1024;
    static final long LIMIT=64L*1024*1024;
    record Version(long length,String digest){}
    final Version version;
    private final InputStream reader;
    private ArchiveLargeSnapshot(Version version,InputStream reader){this.version=version;this.reader=reader;}
    static ArchiveLargeSnapshot capture(Path directory,ImageContent source)throws IOException{
        Path temporary=Files.createTempFile(directory,"sealed-",".tmp",
            java.nio.file.attribute.PosixFilePermissions.asFileAttribute(java.nio.file.attribute.PosixFilePermissions.fromString("rw-------")));
        InputStream reader=null;
        try{
            var digest=sha256();long total=0;
            try(var out=Files.newOutputStream(temporary)){
                byte[] buffer=new byte[BUFFER];int n;
                while((n=source.inputStream().read(buffer))!=-1){
                    if(n==0)continue;
                    total+=n;if(total>LIMIT)throw new IOException("Synthetic snapshot budget");
                    digest.update(buffer,0,n);out.write(buffer,0,n);
                }
            }
            if(total==0||(source.contentLength()!=null&&source.contentLength()!=total))
                throw new IOException("Synthetic snapshot length mismatch");
            reader=Files.newInputStream(temporary);
            Files.delete(temporary); // unlink while read-only descriptor remains open (POSIX lab)
            var snapshot=new ArchiveLargeSnapshot(new Version(total,HexFormat.of().formatHex(digest.digest())),reader);
            reader=null;return snapshot;
        }finally{
            try{if(reader!=null)reader.close();}finally{Files.deleteIfExists(temporary);}
        }
    }
    static MessageDigest sha256(){
        try{return MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    ImageContent content(ImageContent source){
        return new ImageContent(reader,source.filename(),source.mediaType(),version.length());
    }
    @Override public void close()throws IOException{reader.close();}
}
