package cn.mcsqbot;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QqMessageSanitizerTest {
    @Test void replacesObservedOfficialFaceTagAndKeepsFollowingText() {
        String input = "[空岛群] [half_kite head]half_kite："
                + "<faceType=6,faceId=\"0\",ext=\"eyJ0ZXh0IjoiIn0=\">21321";
        assertEquals("[空岛群] [half_kite head]half_kite：[表情]21321", QqMessageText.readable(input));
        assertEquals("[表情]A[表情]", QqMessageText.readable(
                "<faceType=6,faceId=\"0\",ext=\"x\">A<faceType=8,faceId=\"1\",ext=\"y\">"));
    }

    @Test void mapsRawImageAndFilesIncludingLitematic() {
        assertEquals("图[图片]普通[文件]投影[投影文件]", QqMessageText.readable(
                "图[CQ:image,file=https://example.test/p.png]"
                        + "普通[CQ:file,file=report.zip]投影[CQ:file,file=world.LITEMATIC]"));
        assertEquals("[投影文件]", QqMessageText.filePlaceholder("https://example.test/world.litematic?download=1"));
    }

    @Test void parsesOneBotAndOfficialAttachmentsIntoPlaceholders() {
        var oneBot = JsonParser.parseString("""
                {"message":[
                  {"type":"text","data":{"text":"a"}},
                  {"type":"image","data":{"file":"photo.png"}},
                  {"type":"file","data":{"name":"island.litematic","file":"f123"}},
                  {"type":"file","data":{"name":"notes.txt","file":"f456"}}
                ]}
                """).getAsJsonObject();
        assertEquals("a[图片][投影文件][文件]", WebPanel.oneBotMessage(oneBot));

        var official = JsonParser.parseString("""
                {"content":"start <faceType=6,faceId=\\\"0\\\",ext=\\\"x\\\">21321",
                 "attachments":[
                   {"filename":"screen.png","content_type":"image/png"},
                   {"filename":"build.LITEMATIC","content_type":"application/octet-stream"},
                   {"filename":"notes.txt","content_type":"text/plain"}
                 ]}
                """).getAsJsonObject();
        assertEquals("start [表情]21321 [图片] [投影文件] [文件]",
                QqMessageText.normalize(OfficialQq.messageContent(official), false));
    }

    @Test void commandTextPreservesMinecraftCommandArgumentsAndRemovesBotMention() {
        String command = "/指令执行 tellraw @a {\"text\":\"<faceType=6,faceId=0,ext=x>😀\"}";
        assertEquals(command, QqMessageText.commandText(command, false));
        assertEquals(command, QqMessageText.commandText("<@!bot> " + command, true));
    }
}
