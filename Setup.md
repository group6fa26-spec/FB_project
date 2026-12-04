HƯỚNG DẪN CÀI ĐẶT VÀ CHẠY PROJECT (THEO THỨ TỰ)
Project P04 – Customer Feedback & Complaint Management System (chung cư Sunrise). Các lệnh dùng cho Windows PowerShell (môi trường lab của nhóm); cuối tài liệu có bản Linux. Lệnh lấy từ 05-DEPLOY và SYSTEM_OVERVIEW.md. Chạy lần lượt từ Bước 1 đến hết.
Bước 1. Cài phần mềm cần thiết
Cần: JDK 17, Node.js 22, SQL Server (Developer/Express), tùy chọn Docker và Git. Maven không cần cài vì đã có mvnw.
winget install Microsoft.OpenJDK.17
winget install CoreyButler.NVMforWindows
winget install Microsoft.SQLServer.2022.Developer
winget install Git.Git
winget install Docker.DockerDesktop      # tùy chọn
winget install EclipseAdoptium.Temurin.17.JDK
winget install OpenJS.NodeJS.LTS
Mở lại PowerShell, rồi cài Node 22:
nvm install 22
nvm use 22

SSMS tải từ trang Microsoft. Trong SQL Server Configuration Manager: bật TCP/IP cổng 1433 và SQL Server Authentication, sau đó khởi động lại dịch vụ SQL Server. Nếu winget báo không tìm thấy gói, chạy winget search <tên> để lấy mã gói mới.
Bước 2. Kiểm tra phiên bản
java -version        # 17.x
node -v              # v22.x
npm -v
git --version

Nếu mvnw báo không tìm thấy Java: đặt biến môi trường JAVA_HOME trỏ tới thư mục JDK 17 rồi mở lại terminal.
Bước 3. Lấy mã nguồn
cd D:\
# giải nén FB_project-main.zip, hoặc: git clone <link repository của nhóm>
cd FB_project-main

Hai thư mục chính: System-Customer-Feedback-Complaint-Management-main (Backend) và Bonus-FE-main (Frontend).
Bước 4. Tạo database (SSMS hoặc sqlcmd)
CREATE DATABASE feedbackdb;
CREATE DATABASE feedbackdb_test;

Backend đọc cấu hình kết nối tại src/main/resources/application.properties (localhost:1433, databaseName=feedbackdb). Kiểm tra tài khoản và mật khẩu SQL Server khớp với file này.
Bước 5. Cài thư viện và chạy Backend (cổng 8080)
cd System-Customer-Feedback-Complaint-Management-main
.\mvnw.cmd clean install -DskipTests     # tải thư viện, build thử
.\mvnw.cmd spring-boot:run               # chạy Backend

Lần chạy đầu tiên Hibernate tự tạo bảng. Để nguyên cửa sổ này, mở cửa sổ PowerShell mới cho các bước tiếp theo. Tài khoản Quản lý được tạo tự động khi khởi động.
Bước 6. Chạy script ràng buộc và nạp dữ liệu mẫu (sau lần chạy Backend đầu)
-- Trong SSMS, mở và chạy file:
-- System-Customer-Feedback-Complaint-Management-main\database\migrations\V1__relational_integrity_constraints.sql

Lưu ý: mã nguồn chưa có script seed cho feedback_categories và feedback_category_keywords. Nhóm cần nạp danh mục phản hồi và từ khóa phân loại bằng SSMS trước khi demo, nếu không gửi phiếu sẽ thiếu danh mục.
Bước 7. Cài thư viện và chạy Frontend (cổng 5173)
cd Bonus-FE-main
npm install
npm run dev



Remove-Item -Recurse -Force node_modules
npm install

Nếu PowerShell chặn script: Set-ExecutionPolicy -Scope CurrentUser RemoteSigned
Bước 8. Kiểm tra hệ thống đã chạy
curl http://localhost:8080/actuator/health
# kỳ vọng: {"status":"UP"}
 
curl -i http://localhost:8080/api/feedbacks
# kỳ vọng: 401 khi chưa có token
 
curl -X POST http://localhost:8080/api/auth/login -H "Content-Type: application/json" -d "{\"username\":\"<tài khoản>\",\"password\":\"<mật khẩu>\"}"
# kỳ vọng: 200, có token JWT, role, mustChangePassword

•	Giao diện: http://localhost:5173
•	Swagger UI (chỉ lab): http://localhost:8080/swagger-ui/index.html
•	Đăng nhập bằng username (không phải email). Cư dân tự đăng ký sẽ ở trạng thái PENDING, Quản lý duyệt rồi mới đăng nhập được.
Bước 9. Chạy kiểm thử
# Backend: 76 test, cần SQL Server và database feedbackdb_test
cd System-Customer-Feedback-Complaint-Management-main
.\mvnw.cmd test
 
# Frontend
cd ..\Bonus-FE-main
npm run check:fsd
npm run build

Bước 10. Đóng gói chạy production (tùy chọn)
cd System-Customer-Feedback-Complaint-Management-main
.\mvnw.cmd package -DskipTests
 
set SPRING_PROFILES_ACTIVE=prod
set SPRING_DATASOURCE_URL=jdbc:sqlserver://<host>:1433;databaseName=feedbackdb;encrypt=true;trustServerCertificate=false
set SPRING_DATASOURCE_USERNAME=<tài khoản CSDL quyền tối thiểu, không dùng sa>
set SPRING_DATASOURCE_PASSWORD=<mật khẩu>
set JWT_SECRET=<chuỗi ngẫu nhiên từ 32 ký tự>
set CS_MANAGER_USERNAME=<tên>
set CS_MANAGER_PASSWORD=<mật khẩu mạnh>
set MAIL_USERNAME=<gmail gửi thư>
set MAIL_PASSWORD=<mật khẩu ứng dụng 16 ký tự>
set PASSWORD_RESET_URL=https://<domain>/reset-password
set APP_SEED_ADMIN_ENABLED=false
 
java -jar target\feedback-0.0.1-SNAPSHOT.jar

Trước khi bàn giao phải thu hồi các bí mật mặc định đang nằm trong application.properties (mật khẩu sa, JWT secret dev, mật khẩu Quản lý mặc định, SMTP Gmail).
Bước 11. Chạy bằng Docker (tùy chọn)
docker build -t sunrise-feedback-be .
docker run -d --name sunrise-be -p 127.0.0.1:8080:8080 --env-file prod.env -v sunrise-uploads:/app/uploads sunrise-feedback-be
docker logs -f sunrise-be
docker stop sunrise-be

Mã nguồn chưa có docker-compose.yml. Phải gắn volume cho thư mục uploads để không mất tệp đính kèm.
Bước 12. Sao lưu và khôi phục (SQL Server)
BACKUP DATABASE feedbackdb TO DISK = N'D:\backup\feedbackdb.bak' WITH INIT, COMPRESSION, CHECKSUM, STATS = 10;
RESTORE VERIFYONLY FROM DISK = N'D:\backup\feedbackdb.bak' WITH CHECKSUM;
RESTORE DATABASE feedbackdb FROM DISK = N'D:\backup\feedbackdb.bak' WITH REPLACE, RECOVERY;

robocopy uploads D:\backup\uploads_20261202 /MIR

Sao lưu database và thư mục uploads cùng một thời điểm.
Bước 13. Quét bảo mật OWASP ZAP (tùy chọn, chỉ máy lab)
docker pull zaproxy/zap-stable
docker run --rm -t zaproxy/zap-stable zap-baseline.py -t http://host.docker.internal:5173

Chỉ quét môi trường lab của nhóm, không quét hệ thống bên thứ ba.
Phụ lục A. Lỗi thường gặp
•	Cannot open database feedbackdb / Login failed: chưa tạo database, chưa bật TCP 1433 hoặc SQL Authentication, hoặc sai tài khoản trong spring.datasource.*.
•	Đăng nhập báo Dữ liệu JSON không hợp lệ: body phải dùng trường username, không dùng email.
•	Đăng nhập báo chờ Ban quản lý duyệt: tài khoản còn PENDING, Quản lý duyệt ở tab Chờ duyệt.
•	Đăng nhập được nhưng API khác bị chặn: tài khoản đang có mustChangePassword, chỉ gọi được /api/auth/change-password.
•	Bị khóa sau 5 lần sai: đợi 15 phút. HTTP 429: đợi theo header Retry-After.
•	Tải tệp lỗi 400: chỉ nhận JPG, PNG, WEBP, GIF, PDF, tối đa 10 MB/tệp và 5 tệp/phiếu.
•	Trình duyệt báo Invalid CORS request: thêm origin Frontend vào app.cors.allowed-origins.
•	mvnw test lỗi kết nối: cần SQL Server và database feedbackdb_test.
Phụ lục B. Bản Linux (Ubuntu 22.04 trở lên)
sudo apt update
sudo apt install -y openjdk-17-jdk docker.io
curl -o- https://raw.githubusercontent.com/nvm-sh/nvm/v0.40.1/install.sh | bash
source ~/.bashrc
nvm install 22
 
cd System-Customer-Feedback-Complaint-Management-main
./mvnw clean install -DskipTests
./mvnw spring-boot:run
 
cd ../Bonus-FE-main
npm install
npm run dev

