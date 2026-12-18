adb shell appops set com.example.jptvweb SYSTEM_ALERT_WINDOW allow  (cấp quyền Allow display over other apps )
adb shell am start -n com.example.jptvweb/.MainActivity   (cho chạy app qua adb )
// Cấp sẵn quyền tự mở khi khởi động & quyền tự cài đặt bản cập nhật:
adb shell appops set com.example.jptvweb SYSTEM_ALERT_WINDOW allow
adb shell appops set com.example.jptvweb REQUEST_INSTALL_PACKAGES allow
