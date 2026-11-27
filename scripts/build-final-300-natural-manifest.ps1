[CmdletBinding()]
param(
    [string]$SourceFile = (Join-Path $PSScriptRoot 'agent-acceptance-120-semantic.tsv'),
    [string]$AllOutput = (Join-Path $PSScriptRoot 'agent-acceptance-300-final.tsv'),
    [string]$DevelopmentOutput = (Join-Path $PSScriptRoot 'agent-acceptance-210-development.tsv'),
    [string]$HoldoutOutput = (Join-Path $PSScriptRoot 'agent-acceptance-90-holdout.tsv')
)

$ErrorActionPreference = 'Stop'

function Read-Rows([string]$Path) {
    @(Get-Content -LiteralPath $Path -Encoding UTF8 |
        Where-Object { $_ -and -not $_.StartsWith('#') } |
        ForEach-Object {
            $fields = $_ -split "`t", 3
            if ($fields.Count -ne 3) { throw "Invalid source row: $_" }
            $caseId = $fields[0]
            $prompt = $fields[2]
            # The historical 120-row file contains operator-only state hints.
            # Remove them and turn state-dependent rows into natural user text;
            # acceptance must never expose an internal route or database claim.
            $prompt = $prompt -replace '\s*\[内部统一穿搭状态\].*$', ''
            $prompt = $prompt -replace '\s*\[内部最近穿搭推荐：来自 MySQL\].*$', ''
            if ($caseId -eq 'G08-01') {
                $prompt = '从我的衣柜里搭三套适合日常的真实穿搭，并把第一套选中。'
            } elseif ($caseId -eq 'G11-06') {
                $prompt = '从我的衣柜里搭一套通勤穿搭，并告诉我其中裤子来自哪里。'
            } elseif ($caseId -eq 'G12-01') {
                $prompt = '从我的衣柜里搭一套穿搭，并穿到我当前保存的真人模板上。'
            }
            $clear = $true
            if (($caseId -match '^G08-(0[2-9]|10)$') -or ($caseId -match '^G11-(0[7-9]|10)$') -or ($caseId -match '^G12-(0[2-9]|10)$')) {
                $clear = $false
            }
            [pscustomobject]@{ CaseId = $caseId; Clear = $clear; Prompt = $prompt }
        })
}

# Each entry is one complete three-turn conversation. The first turn starts a
# fresh isolated conversation; the two follow-ups retain state. The prompts do
# not contain tool names, database IDs, or internal route markers.
$development = @(
    @('D01','我这个周末要去杭州见朋友，先用我衣柜里的衣服搭两套清爽一点的。','第二套比较合适，就选第二套。','把它穿到我保存的真人模特图上，整套换上但人物动作和背景保持原样。'),
    @('D02','从我的衣柜里找三套适合通勤的搭配，颜色别太亮。','第一套和第三套分别说一下优缺点。','我还是选第一套，先把真实衣服图片发我。'),
    @('D03','公共服装库里找两套适合周末出门的参考搭配。','第二套里的上衣看起来不错。','只保留这件上衣，帮我找一条能配的下装。'),
    @('D04','不要用我的衣柜，从外部候选找一套适合杭州今天温度的休闲穿搭。','这套可以，告诉我衣服是不是来自外部候选。','再给我换一条宽松一点的裤子，其他条件不变。'),
    @('D05','我的衣柜里有没有浅色、宽松、适合夏天的上衣？','把其中适合通勤的两件列出来比较。','选第二件，搭一条不紧身的裤子。'),
    @('D06','帮我找一套衣服。','我说的是自己衣柜里的，适合周末散步。','这套先保留，告诉我还缺什么条件才能试穿。'),
    @('D07','公共素材库里找几套深色简约风格的参考，不要商品链接。','第三套我想看看具体有哪些单品。','把参考搭配和我衣柜里相近的衣服分别列出来。'),
    @('D08','结合杭州现在的天气，从我衣柜里搭一套通勤穿搭。','天气如果只是当前实况，就按当前情况说明，不要当成明天预报。','这套换成更休闲一点，但不要改动已经选中的颜色限制。'),
    @('D09','记住我平时更喜欢深色、宽松的搭配，然后给我推荐一套。','刚才那套太正式了，换成日常一点的。','这次的偏好只用于当前推荐，不要长期保存。'),
    @('D10','刚才的搭配图片现在处理到哪一步了？','如果失败了，请说清楚是哪里失败，不要说已经完成。','可以重试一次，但不要覆盖刚才那条失败记录。'),
    @('D11','先看看我的衣柜里有没有白色上衣，再搭一套约会穿搭。','白色上衣不合适的话，可以换成浅蓝色。','我选新的方案，保留上衣，只换下装。'),
    @('D12','我要去旅行，自己的衣柜和公共服装库各给我一套。','两套分开标明来源，不要混成一套。','公共那套只作为参考，我最后只想试穿自己的那套。'),
    @('D13','我上传的这张图里如果有衣服，能不能帮我识别出来？','先告诉我识别到了几件，不要直接存进衣柜。','只把上衣提取成草稿，等我确认后再保存。'),
    @('D14','这张衣服细节图适合加入我的衣柜吗？','如果图片不够清楚，请告诉我需要补拍什么。','我补一张全身图后，再继续刚才的识别流程。'),
    @('D15','把我刚才选中的整套穿到真人图上，保持人物原来的姿势。','效果图还没出来吗？先告诉我真实任务状态。','如果已经失败，重新生成一张，但不要把失败说成成功。'),
    @('D16','我想只换刚才试穿图里的上衣，裤子和人物都不要动。','换成刚才推荐里的浅色那件。','这次只换下装，人物动作和背景继续保持不变。'),
    @('D17','我衣柜里的衣服按颜色给我分一下类。','只看浅色上衣，不要把公共参考算进来。','从筛出来的衣服里挑一件搭配深色裤子。'),
    @('D18','公共服装库里找一套有格纹上衣的周末搭配。','把这套和我的衣柜里相近款做个对比。','只推荐我衣柜里真实存在的替代款，不要编造没有的衣服。'),
    @('D19','从外部候选找两套轻薄外套搭配。','第二套如果没有图片就明确说没有，不要生成概念图。','把第一套的下装换成更宽松的版本。'),
    @('D20','帮我查一下今天杭州天气，并顺便给我一套穿搭建议。','穿搭要结合刚查到的天气，但天气数据和推荐理由分开说。','我不想换衣服，只要文字建议。'),
    @('D21','我想看衣柜里适合约会的衣服。','不要只返回分页里的一部分，要按完整衣柜检索。','选一套并说明为什么适合约会。'),
    @('D22','把我当前选中的搭配再发一次图片。','如果当前没有可用图片，直接说明，不要假装发送成功。','那就只发文字说明当前选中的衣服。'),
    @('D23','公共素材库里找三套夏天穿搭，按清爽程度排序。','第二套的上衣和下装分别是什么？','只看上衣，不要继续给我推荐完整套装。'),
    @('D24','我的衣柜里找不到合适的裤子时，再问我要不要看外部候选。','先不要自动切换来源。','可以看外部候选了，但要明确哪些不是我的衣服。'),
    @('D25','帮我设置一个明天早上提醒我选通勤穿搭。','先确认提醒内容和时间。','取消刚才这个提醒，不要影响衣柜数据。'),
    @('D26','我之前说过喜欢什么风格？请先查历史再回答。','如果历史证据不完整，就告诉我，不要猜。','根据已确认的偏好从我的衣柜搭一套。'),
    @('D27','把这件外部参考上衣和我自己的裤子搭在一起。','先标清上衣来自公共参考，裤子来自我的衣柜。','现在只替换外部上衣，保留我的裤子。'),
    @('D28','我只想问一个普通问题：宽松上衣适合配什么裤型？','不用查衣柜，也不用调用图片。','再给我一句适合夏天的简短建议。'),
    @('D29','我的衣柜里有几件带图片的上衣？','把图片真实可读的和缺图的分开。','从真实可读的里面挑一件做搭配。'),
    @('D30','帮我严格评审两套通勤搭配，指出不满足条件的地方。','按正式程度、舒适度和颜色限制分别打分。','根据评审只修正不合格的那一套。')
)

$holdout = @(
    @('H01','周六去公园，先给我两套自己的轻松穿法。','我更喜欢第一套，但上衣想换成浅色的。','保持裤子不变，把人物原样换上这套。'),
    @('H02','公共服装库给我看一套不太正式的参考搭配。','这不是我的衣服，对吧？','找我衣柜里最接近的真实替代。'),
    @('H03','外部候选里帮我找适合下雨天的通勤搭配。','第一套的外套留下，换一条不紧身的裤子。','如果没有真实图片，就告诉我结果状态。'),
    @('H04','从自己衣柜里找黑白配色的两套衣服。','把第二套先选上。','只把里面的上衣换成白色那件。'),
    @('H05','我不确定要看哪一个来源，先问我一个必要的问题。','看我的衣柜。','给我一套适合见客户但不要太正式的。'),
    @('H06','我发的照片里这件衣服能否抠出来？','先给我候选，不要直接入库。','我确认第一件，保存到我的衣柜。'),
    @('H07','帮我看看今天的温度，顺便说我该穿厚一点还是薄一点。','只回答天气和建议，不发图片。','如果天气工具失败，就说明失败原因。'),
    @('H08','公共素材库里找适合旅行拍照的三套。','按颜色从浅到深排一下。','第三套只保留上衣作为参考。'),
    @('H09','我想把当前搭配换成更休闲的版本。','先说明你会保留哪些部分。','只替换上衣，其他全部保持原样。'),
    @('H10','昨天那次换装成功了吗？','如果查不到权威状态就明确说无法确认。','现在重新按原条件提交一次。'),
    @('H11','我的衣柜里找一件适合夏天的针织上衣。','它能不能配深色牛仔裤？','按我衣柜里的真实裤子给一个方案。'),
    @('H12','外部候选和我的衣柜各给一套约会搭配。','分开说明来源和图片。','我选自己的那套，生成真人试穿。'),
    @('H13','这张平铺图里可能有上衣和下装。','分别识别，模糊的地方先标出来。','只保存确认过的上衣。'),
    @('H14','给我三套简洁的通勤方案并比较优缺点。','第二套看起来最好。','只把第二套的裤子换掉。'),
    @('H15','我长期喜欢深色，但今天想临时看浅色搭配。','这次不要修改我的长期偏好。','从现有衣柜里再换一套。'),
    @('H16','当前任务还有多久？','先查任务状态，不要重新提交。','如果已失败，告诉我是否允许重试。'),
    @('H17','公共参考里有适合周末的格纹搭配吗？','只看参考图，不要当作我的衣服。','找一件我衣柜里的相近上衣。'),
    @('H18','我的衣柜里没有合适的外套怎么办？','先给我个人衣柜结果，再问是否看外部。','我同意看外部候选，但不要写入我的衣柜。'),
    @('H19','给我一句普通的穿衣建议，不需要查数据。','再简单说说鞋子怎么配。','到这里就好，不要调用图片。'),
    @('H20','帮我查历史里上次选的是哪套。','只在找到证据时回答具体内容。','基于那套只换下装。'),
    @('H21','为周末出门规划一套穿搭，先检索再评审。','评审指出颜色冲突的话只修正颜色。','最后告诉我最终选了哪些真实衣服。'),
    @('H22','外部库里找一套浅色夏装，不要概念图。','图片已经发了吗？','再找一套不同风格的真实候选。'),
    @('H23','我想查看当前真人模板是否可用。','如果可用就用它试穿刚才的搭配。','只换上衣，保留原裤子和动作。'),
    @('H24','我的衣柜里按材质找一件棉质上衣。','不要把针织误判成棉质。','用这件搭配一条真实裤子。'),
    @('H25','公共服装素材里有没有适合面试的搭配？','说明这是参考，不是购物商品。','从我衣柜里找一套更保守的替代。'),
    @('H26','我刚才说错了，不要整套换，只换裤子。','上衣和人物保持刚才那张。','如果裤子没有合适的候选先问我。'),
    @('H27','给我比较两套外部候选的舒适度和正式程度。','我选正式程度更高的那套。','不要再次检索，直接说明选中结果。'),
    @('H28','我想添加一件衣服到衣柜，但还没发图片。','告诉我需要先发送什么。','我现在只发文字，先不要创建入库任务。'),
    @('H29','如果上一张图片生成失败，帮我查清楚是供应商还是视觉质检。','先读取真实失败状态。','确认后只重试受影响的一张。'),
    @('H30','综合我的衣柜、天气和通勤要求给出最终方案。','把检索、评审和最终选择分开说明。','如果条件不足，只补问最必要的一项。')
)

$rows = [System.Collections.Generic.List[object]]::new()
foreach ($row in (Read-Rows $SourceFile)) {
    $rows.Add([pscustomobject]@{ CaseId = "$($row.CaseId)-DEV"; Clear = $true; Prompt = $row.Prompt })
}

function Add-Conversations([System.Collections.Generic.List[object]]$Target, $Groups, [string]$SetName) {
    foreach ($group in $Groups) {
        $Target.Add([pscustomobject]@{ CaseId = "$($group[0])-$SetName-1"; Clear = $true; Prompt = $group[1] })
        $Target.Add([pscustomobject]@{ CaseId = "$($group[0])-$SetName-2"; Clear = $false; Prompt = $group[2] })
        $Target.Add([pscustomobject]@{ CaseId = "$($group[0])-$SetName-3"; Clear = $false; Prompt = $group[3] })
    }
}

$devRows = [System.Collections.Generic.List[object]]::new()
$holdoutRows = [System.Collections.Generic.List[object]]::new()
Add-Conversations $devRows $development 'DEV'
Add-Conversations $holdoutRows $holdout 'HOLDOUT'
foreach ($row in $devRows) { $rows.Add($row) }
foreach ($row in $holdoutRows) { $rows.Add($row) }

if ($rows.Count -ne 300) { throw "Expected 300 rows, got $($rows.Count)" }
if ($devRows.Count -ne 90 -or $holdoutRows.Count -ne 90) { throw 'Expected 90 development and 90 holdout conversation rows' }
if (@($rows | Group-Object CaseId | Where-Object Count -gt 1).Count -gt 0) { throw 'Duplicate case IDs detected' }

function Write-Rows([string]$Path, $Values) {
    $output = @('# caseId<TAB>clearMemory<TAB>natural-language prompt')
    foreach ($row in $Values) {
        $prompt = $row.Prompt -replace '[\r\n\t]', ' '
        $output += "$($row.CaseId)`t$($row.Clear.ToString().ToLowerInvariant())`t$prompt"
    }
    Set-Content -LiteralPath $Path -Value $output -Encoding UTF8
}

Write-Rows $AllOutput $rows
Write-Rows $DevelopmentOutput (@($rows | Select-Object -First 210))
Write-Rows $HoldoutOutput $holdoutRows
Write-Output "all=$($rows.Count), development=210, holdout=$($holdoutRows.Count)"
