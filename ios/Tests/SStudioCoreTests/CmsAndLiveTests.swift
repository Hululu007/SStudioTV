import Foundation
import Testing
@testable import SStudioCore

@Suite("CMS JSON/XML & LiveParser")
struct CmsAndLiveTests {
    @Test("Apple CMS JSON parsing and directFirst filtering")
    func cmsJsonParsingAndDirectFirst() throws {
        let json = """
        {
          "class": [
            { "type_id": "1", "type_name": "电影" },
            { "type_id": "2", "type_name": "剧集" }
          ],
          "list": [
            {
              "vod_id": "42",
              "vod_name": "漫长的季节",
              "vod_pic": "https://img.example/1.jpg",
              "vod_remarks": "全12集",
              "vod_year": "2023",
              "vod_area": "大陆",
              "type_name": "剧集",
              "vod_director": "辛爽",
              "vod_actor": "范伟,秦昊",
              "vod_content": "<p>桦林往事</p>",
              "vod_play_from": "shareyun$$$lzm3u8",
              "vod_play_url": "第1集$https://share.example/play/1#第2集$https://share.example/play/2$$$第1集$https://cdn.example/1.m3u8#第2集$https://cdn.example/2.m3u8"
            }
          ]
        }
        """
        let page = VodJson.parsePage(json)
        #expect(page.classes.count == 2)
        #expect(page.list.count == 1)

        let vod = try #require(page.list.first)
        #expect(vod.name == "漫长的季节")
        #expect(vod.content == "桦林往事")
        #expect(vod.flags.count == 2)

        let directVod = vod.directFirst()
        #expect(directVod.flags.count == 1)
        #expect(directVod.flags[0].name == "lzm3u8")
        #expect(directVod.flags[0].episodes.count == 2)
        #expect(directVod.flags[0].episodes[0].url == "https://cdn.example/1.m3u8")

        let playJson = #"{"url":["1080P","https://cdn.example/1080.m3u8","720P","https://cdn.example/720.m3u8"],"header":{"Referer":"https://cdn.example/"},"parse":0}"#
        let playInfo = try VodJson.parsePlay(playJson, fallbackUrl: "")
        #expect(playInfo.url == "https://cdn.example/1080.m3u8")
        #expect(playInfo.alternatives == ["https://cdn.example/720.m3u8"])
        #expect(playInfo.headers["Referer"] == "https://cdn.example/")
        #expect(playInfo.parse == false)
    }

    @Test("Apple CMS XML parsing with CDATA and directFirst")
    func cmsXmlParsing() throws {
        let xml = """
        <?xml version="1.0" encoding="utf-8"?>
        <rss version="5.1">
          <list page="1" pagecount="1">
            <video>
              <id>1001</id>
              <name><![CDATA[三体]]></name>
              <type>国产剧</type>
              <pic>https://img.example/santi.jpg</pic>
              <year>2023</year>
              <area>中国大陆</area>
              <note>全30集</note>
              <director>杨磊</director>
              <actor>张鲁一,于和伟</actor>
              <des><![CDATA[<div>纳米中心科学家汪淼...</div>]]></des>
              <dl>
                <dd flag="bfzym3u8"><![CDATA[第1集$https://cdn.example/s1.m3u8#第2集$https://cdn.example/s2.m3u8]]></dd>
                <dd flag="bfzyyun"><![CDATA[第1集$https://yun.example/s1]]></dd>
              </dl>
            </video>
          </list>
          <class>
            <ty id="1">电影</ty>
            <ty id="2">国产剧</ty>
          </class>
        </rss>
        """
        let page = CmsXmlParser.parse(xml)
        #expect(page.classes == [VodClass(id: "1", name: "电影"), VodClass(id: "2", name: "国产剧")])
        let vod = try #require(page.list.first)
        #expect(vod.id == "1001")
        #expect(vod.name == "三体")
        #expect(vod.content == "纳米中心科学家汪淼...")
        #expect(vod.flags.count == 2)
        #expect(vod.directFirst().flags.map(\.name) == ["bfzym3u8"])
    }

    @Test("LiveParser TXT playlist parsing")
    func liveParserTxtFormat() {
        let txt = """
        // 注释行
        央视频道,#genre#
        CCTV1,http://live.example/cctv1_a.m3u8#http://live.example/cctv1_b.m3u8
        CCTV1,http://live.example/cctv1_a.m3u8#http://live.example/cctv1_c.m3u8
        CCTV5,http://live.example/cctv5.m3u8

        卫视频道,#genre#
        湖南卫视,http://live.example/hn.m3u8
        """
        let groups = LiveParser.parse(txt)
        #expect(groups.count == 2)
        #expect(groups[0].name == "央视频道")
        #expect(groups[0].channels.count == 2)
        #expect(groups[0].channels[0].name == "CCTV1")
        #expect(groups[0].channels[0].urls == [
            "http://live.example/cctv1_a.m3u8",
            "http://live.example/cctv1_b.m3u8",
            "http://live.example/cctv1_c.m3u8",
        ])
        #expect(groups[1].name == "卫视频道")
        #expect(groups[1].channels[0].name == "湖南卫视")
    }

    @Test("LiveParser M3U playlist parsing")
    func liveParserM3uFormat() {
        let m3u = """
        #EXTM3U
        #EXTINF:-1 tvg-logo="https://img.example/cctv1.png" group-title="央视",CCTV1
        http://live.example/1a.m3u8
        #EXTINF:-1 tvg-logo="https://img.example/cctv1.png" group-title="央视",CCTV1
        http://live.example/1b.m3u8
        #EXTINF:-1 group-title="",电影频道
        http://live.example/movie.m3u8
        """
        let groups = LiveParser.parse(m3u)
        #expect(groups.count == 2)
        #expect(groups[0].name == "央视")
        #expect(groups[0].channels[0].name == "CCTV1")
        #expect(groups[0].channels[0].logo == "https://img.example/cctv1.png")
        #expect(groups[0].channels[0].urls == ["http://live.example/1a.m3u8", "http://live.example/1b.m3u8"])
        #expect(groups[1].name == "未分组")
        #expect(groups[1].channels[0].name == "电影频道")
    }
}
