package cn.zhuatech.aftercare;

import static cn.zhuatech.aftercare.Store.check;
import java.io.IOException;
import java.util.Locale;
import java.util.Objects;
import org.springframework.web.multipart.MultipartFile;

/** 单据附件与渠道回执共用的大小、文件头和扩展名校验。上海如静知华信息科技有限公司 https://www.zhuatech.cn/ */
record VerifiedFile(String name,String mime,byte[] bytes) {
    static VerifiedFile read(MultipartFile file) throws IOException {
        check(file!=null && file.getSize()>0 && file.getSize()<=4*1024*1024,"附件大小须在 1 字节至 4 MB");
        byte[] data=file.getBytes();
        check(data.length==file.getSize(),"附件内容不完整");
        String mime;
        if(prefix(data,0x25,0x50,0x44,0x46,0x2d)) mime="application/pdf";
        else if(prefix(data,0x89,0x50,0x4e,0x47,0x0d,0x0a,0x1a,0x0a)) mime="image/png";
        else if(prefix(data,0xff,0xd8,0xff)) mime="image/jpeg";
        else throw new IllegalArgumentException("只接收 PDF、PNG、JPEG，文件内容与格式须匹配");
        String name=Objects.toString(file.getOriginalFilename(),"").replaceAll("[\\\\/\\p{Cntrl}]","_");
        check(!name.isBlank() && name.length()<=180,"文件名为空或过长");
        String lower=name.toLowerCase(Locale.ROOT);
        check(switch(mime) {
            case "application/pdf" -> lower.endsWith(".pdf");
            case "image/png" -> lower.endsWith(".png");
            default -> lower.endsWith(".jpg")||lower.endsWith(".jpeg");
        },"附件扩展名须与 PDF、PNG 或 JPEG 内容一致");
        return new VerifiedFile(name,mime,data);
    }
    private static boolean prefix(byte[] data,int... values) {
        if(data.length<values.length)return false;
        for(int i=0;i<values.length;i++)if((data[i]&255)!=values[i])return false;
        return true;
    }
}
