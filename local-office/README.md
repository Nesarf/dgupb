# local-office

DSH Go 原生的文档读取工具：把 MAS Go 内置的 LibreOffice 文档能力重写成手机 App 内可用的插件面板。

- 从手机文件选择器选一份 Word / Excel / PPT / PDF / HTML / TXT；
- 用 DSH Go 宿主已安装的 LibreOffice（`/usr/bin/soffice`）在临时目录转换为文本；
- 面板显示文件名、格式、总字数和前 5000 字，可一键复制文字或清空；
- 单文件上限 8 MB（DSH Go 文件选择器的限制），不修改手机里的原文件。
