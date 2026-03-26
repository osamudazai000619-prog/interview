import os
import requests
import mimetypes
import time

# ================= 配置区域 (已更新为绝对路径) =================

# 1. 后端地址 (保持默认，除非你修改了端口)
BASE_URL = "http://localhost:8080"
API_ENDPOINT = "/api/knowledgebase/upload"
FULL_URL = f"{BASE_URL}{API_ENDPOINT}"

# 2. 【关键修改】本地知识库文件夹绝对路径 (Windows 格式)
# 注意：Python 字符串中反斜杠需要转义，或者使用 r"" 原始字符串
SOURCE_FOLDER = r"D:\github_project\JavaGuide\docs"

# 3. 认证信息 (关键！)
# ⚠️ 如果运行后提示 401/403 错误，请必须填写此项！
# 获取方法：
# 1. 浏览器打开你的项目页面并登录
# 2. 按 F12 -> Network (网络) -> 点击任意一个成功的请求 (如 list 或 upload)
# 3. 复制 Request Headers 中的 "Cookie" 或 "Authorization" 值填在下面
HEADERS = {
    # 示例 (取消注释并填入真实值):
    # "Cookie": "JSESSIONID=xxxxxxxxxxxx; Path=/",
    # "Authorization": "Bearer eyJhbGciOiJIUzI1NiIsInR5cCI6..."
}

# 4. 默认知识库分类 (可选)
DEFAULT_CATEGORY = "Java-Core"


# ===========================================

def get_all_files(root_folder):
    """遍历文件夹获取所有 md, txt, pdf 文件"""
    files_list = []

    # 检查路径是否存在
    if not os.path.exists(root_folder):
        print(f"❌ 严重错误：找不到文件夹 -> {root_folder}")
        print("💡 请检查路径是否正确，或者文件夹是否被移动。")
        return files_list

    print(f"✅ 成功定位到目录: {root_folder}")

    for root, _, files in os.walk(root_folder):
        for file in files:
            # 只处理 markdown, text, pdf 文件
            if file.endswith(('.md', '.txt', '.pdf')):
                # 跳过隐藏文件
                if file.startswith('.'):
                    continue
                full_path = os.path.join(root, file)
                files_list.append(full_path)
    return files_list


def upload_file(file_path):
    """单个文件上传逻辑"""
    filename = os.path.basename(file_path)

    # 猜测 MIME 类型
    mime_type, _ = mimetypes.guess_type(file_path)
    if mime_type is None:
        mime_type = 'application/octet-stream'

    try:
        with open(file_path, 'rb') as f:
            # 构建 FormData (完全模拟前端代码)
            files = {
                'file': (filename, f, mime_type)
            }

            data = {
                'name': filename,
                'category': DEFAULT_CATEGORY
            }

            response = requests.post(FULL_URL, headers=HEADERS, files=files, data=data, timeout=30)

            if response.status_code in [200, 201]:
                # 简单判断成功
                return True, f"✅ 成功: {filename}"
            else:
                # 打印具体错误信息以便调试
                err_msg = response.text[:200]  # 截取前200字符
                return False, f"❌ 失败 ({response.status_code}): {filename} - {err_msg}"

    except FileNotFoundError:
        return False, f"❌ 文件未找到: {filename}"
    except Exception as e:
        return False, f"❌ 异常: {filename} - {str(e)}"


def main():
    print("=" * 60)
    print("🚀 JavaGuide 批量知识库上传工具 (Windows 版)")
    print("=" * 60)
    print(f"📂 源目录: {SOURCE_FOLDER}")
    print(f"🌐 目标接口: {FULL_URL}")

    # 先检查路径
    if not os.path.exists(SOURCE_FOLDER):
        print("\n❌ 停止执行：源目录不存在！")
        print("请确认 D:\\github_project\\JavaGuide\\docs 是否存在。")
        return

    files = get_all_files(SOURCE_FOLDER)

    if not files:
        print("\n💤 没有找到任何可上传的文件 (.md, .txt, .pdf)")
        print("请确认该目录下是否有内容。")
        return

    print(f"📦 共发现 {len(files)} 个文件待上传\n")
    print("开始上传 (按 Ctrl+C 可随时中断)...\n")

    success_count = 0
    fail_count = 0

    for idx, file_path in enumerate(files, 1):
        status, msg = upload_file(file_path)
        print(f"[{idx}/{len(files)}] {msg}")

        if status:
            success_count += 1
        else:
            fail_count += 1

        # 延时 0.2 秒，防止瞬间请求过多导致后端向量处理队列堵塞
        time.sleep(0.2)

    print("\n" + "=" * 60)
    print(f"🎉 全部完成!")
    print(f"✅ 成功: {success_count} 个")
    print(f"❌ 失败: {fail_count} 个")
    print("=" * 60)

    if fail_count > 0:
        print("\n💡 提示：如果有大量 401/403 错误，请在脚本中配置 HEADERS (Cookie/Token)。")


if __name__ == "__main__":
    # 设置控制台编码为 UTF-8，防止中文文件名乱码 (Windows 特有)
    import sys

    if sys.platform == 'win32':
        import io

        sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding='utf-8', errors='replace')

    main()