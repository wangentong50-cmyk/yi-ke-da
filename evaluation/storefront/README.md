# 门店 Agent 评测执行器

这是调用现有门店 Agent 的独立 Python 执行/判分脚本，不新增业务 Agent。
已确认范围由审核 JSON 决定，脚本拒绝版本不符、未确认、重复或未经批准的用例。
旧微信能力不在范围内。

```powershell
python -m unittest discover -s evaluation/storefront -p test_runner.py
python evaluation/storefront/run.py --approval '审核JSON绝对路径' --workers 2
# 接入新适配器后，只跑此前未执行的批准用例
python evaluation/storefront/run.py --approval '审核JSON绝对路径' --workers 1 --cases OWN-02 OWN-03 OWN-04 QUOTE-03 QUOTE-07
python evaluation/storefront/summarize.py --runs '批次1目录' '批次2目录' --out '汇总目录'
```

要求本地8092服务及其本地MySQL依赖可用。复用已有HTTP和隔离终端助手；每例创建独立测试终端和会话，结束撤销自己的终端，不使用或注销顾客终端。偏好用例注册独立测试账号，凭据只在进程内。审计记录留库。真实模型调用可能产生费用，不自动重复失败的用例。

运行产物默认位于 ignored 的 `target/storefront-evaluation-runs/时间戳/`，包含审核证据、运行代码副本、目录冻结及哈希、每例请求/决策/返回商品证据、JSON和HTML报告。原始运行记录不因改判分规则而覆盖。汇总器保留批次、尝试和评分修订来源，不发送业务请求。

## 判分边界

- `PASS`：本适配器声明覆盖的必需检查全部有事实证明。本轮为目录属性合同测试，不是实物颜色或生成视觉质量保证。
- `FAIL`：已经检查的业务条件失败；存在未覆盖断言时仍保留失败。文字续接变体另标注，不能混作按钮测试。
- `PARTIAL`：已执行且现有检查通过，但尚有未测断言，不能计入完整通过。
- `BLOCKED_ADAPTER`：已批准但缺执行/判分条件，没有调用业务，不计通过。
- `ERROR_EXECUTION`：网络、适配器或观测异常；不能算业务通过，也不能直接归因模型理解失败。

接口200、空数组、仅说“已提交”、仅申请工具权限，都不等于任务完成。独立Python判分直接核对冻结目录，未调用生产过滤器来给生产过滤器自己打分。颜色别名使用显式版本化评分规则；评分器有反例测试，防止短裤、无身份商品和副色冒充主色混过。

首版故意保留缺口：真实录音、确定性工具/语义故障注入、完整异步试穿来源核对、独立生成外观判断以及部分照片/引用终态仍未完整接入。已有前端模拟API测试单列，不包装成真实端到端通过。供应商没有完整用量和账单时，费用记未知，不记0。未引入DeepEval/其他AI裁判；后续可用于搭配理由等软指标，硬条件继续代码判分。
