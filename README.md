# VK IPTV — Web Player & Android TV App

Phần mềm xem IPTV đa nền tảng (Web Python + Ứng dụng Android TV / Android Mobile) do **Văn Khánh** phát triển.

![VK IPTV Banner](assets/vk-iptv-banner.png)

## Tính năng chính
- **Đa giao thức & định dạng**: MPEG-DASH (`.mpd`) giải mã **ClearKey DRM** (`{"kid":"key"}`, JWK, `kid:key`) & Widevine, **HLS** (`.m3u8`), **M3U/M3U8**, **FLV** (`.flv`), **MPEG-TS** (`.ts`), **Xtream Codes API** và **UDP/RTP** (hỗ trợ cả Multicast `udp://@239.x.x.x:port`).
- **Tối ưu khởi chạy nhanh**: Bỏ qua `minBufferTime` kéo dài, tải trước phân đoạn (segment prefetch), tối ưu buffer khởi chạy `500ms` trên Media3 ExoPlayer và Proxy HTTP keep-alive trên Python.
- **Tương thích hoàn toàn Android TV (Điều khiển từ xa)**:
  - `◄` (Trái) / `MENU`: Mở danh sách kênh & nhóm kênh
  - `▲` / `▼` hoặc `CH+` / `CH-`: Chuyển kênh nhanh
  - `►` (Phải): Mở bảng chọn chất lượng phát (`Tự động`, `1080p`, `720p`...)
  - `OK` / `ENTER`: Hiện thanh điều khiển OSD (Chất lượng, Âm thanh, Tải lại, Thêm nguồn, Donate)
  - `BACK`: Đóng bảng điều khiển hoặc bấm 2 lần để thoát

## Chạy bản Web (Python)
```bash
pip install -r requirements.txt
python app.py
```
Truy cập trên máy tính: `http://127.0.0.1:5000` (hoặc IP mạng LAN hiển thị trên terminal để mở trên điện thoại).

## Tải file cài đặt Android TV (.APK)
File APK được tự động build bằng GitHub Actions trong mục **Releases (`latest-apk`)** hoặc tab **Actions → Build VK IPTV Android TV APK**.

## Nhà phát triển & Ủng hộ
- **Nhà phát triển**: Văn Khánh
- **Zalo / Điện thoại**: `0325456250`
- **Donate (MB Bank)**: `0325456250` — Chủ TK: **Văn Khánh**
