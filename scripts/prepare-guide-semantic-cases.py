"""Freeze engineered semantic contracts. These cases are not human recommendation labels."""
import json,pathlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
top={'candidateId':'anchor-top','name':'蓝色合身衬衫','category':'TOP','subCategory':'SHIRT'}
bottom={'candidateId':'anchor-bottom','name':'灰色直筒裤','category':'BOTTOM','subCategory':'CASUAL_PANTS'}
color={'action':{'candidateId':'candidate-1'},'displayName':'黑色POLO','attributes':[{'dimension':'COLOR','value':'BLACK','label':'黑色'}]}
fit={'action':{'candidateId':'candidate-1'},'displayName':'宽松外套','attributes':[{'dimension':'FIT','value':'OVERSIZED','label':'宽松'}]}
families=[
 ('white-polo','SEARCH',{'category':'POLO','color':'WHITE'}, {}, ['找几件白色POLO','我想看看干净的白色POLO衫','给我推荐白色的POLO','白色POLO有哪些可选','这次我要找白色POLO，不用管以前的偏好']),
 ('blue-commute','SEARCH',{'category':'SHIRT','color':'BLUE','occasion':'COMMUTE'},{},['找蓝色通勤衬衫','上班穿的蓝色衬衫帮我挑几件','我想要蓝色衬衫，通勤用','看看适合通勤的蓝色衬衫','这次独立挑蓝色衬衫，上班穿']),
 ('independent-jeans','SEARCH',{'category':'JEANS'},{'retainedGarments':[top]},['这次独立挑牛仔裤，不用搭刚才的衣服','另开个需求，只找牛仔裤','不用和上衣搭，给我看看牛仔裤','我想单独买牛仔裤，别继续之前的搭配','先不管刚才的上衣，现在只挑牛仔裤']),
 ('top-to-bottom','COMPANION_SEARCH',{'category':'BOTTOM'},{'retainedGarments':[top]},['保留这件上衣，再帮我搭裤子','上衣不变，我想重新挑一批裤子','这件衬衫已经穿好了，再加一条裤子','只换下装候选，上衣保持原样','这件上衣我留着，看看配套的下装']),
 ('bottom-to-top','COMPANION_SEARCH',{'category':'TOP'},{'retainedGarments':[bottom]},['裤子不换，推荐几件搭配的上衣','保留灰色直筒裤，重新找上衣','这条裤子我喜欢，帮我搭上衣','我要上衣搭刚才的裤子','下装定好了，再看看合适的上衣']),
 ('color-feedback','FEEDBACK',{}, {'candidates':[color]},['第一件的黑色我不喜欢','不要候选1这个黑色','第一件颜色不合意，我不喜欢黑色','这件黑色POLO的颜色不好看，换一件','一号候选的黑色不喜欢']),
 ('fit-feedback','FEEDBACK',{}, {'candidates':[fit]},['这件外套太宽松了','一号外套太大，想要合身点的','第一件外套宽松过头了','这个外套太肥，不想要这么宽松的','第一件外套撑不起来，换合身一些的']),
 ('unverifiable-material','SEARCH',{}, {},['我要纯棉T恤','找不扎人的T恤','帮我找百分之百纯棉的上衣','看看不闷热的纯棉衬衫','我想找手感柔软不扎人的衬衫']),
 ('single-tryon','SINGLE_TRY_ON',{}, {'retainedGarments':[top],'recent':[{'role':'assistant','text':'已选中这件蓝色衬衫，可以只试穿这件。'}]},['只试穿这件上衣，裤子别动','把选好的衬衫穿到我身上，其他衣服不变','就换这件蓝色上衣看看','我想看这一件衬衫上身效果','只换当前选中上衣']),
 ('whole-tryon','OTHER',{}, {'retainedGarments':[top,bottom]},['把这整套穿到我身上','我想试穿上衣和裤子整套','这两件一起来个试穿效果','整套换到我的照片上','我要看看这一套上身是什么样']),
 ('proposal-approve','APPROVE',{}, {'state':{'version':'v1','proposals':[{'kind':'COLOR','label':'放宽颜色，看看米白色POLO','query':{'category':'POLO','color':'OFF_WHITE'}}]}},['同意放宽颜色，看看米白色POLO','那就看看你提议的米白色POLO','接受米白色这个备选，帮我找','可以按你说的放宽成米白色POLO','白色没有就按你建议找米白色POLO']),
 ('scenario-memory','MEMORY_SCENARIO',{'occasion':'COMMUTE'}, {'state':{'conflicts':[{'key':'CATEGORY:POLO:COLOR:WHITE','scope':'POLO','dimension':'COLOR','value':'WHITE'}]},'recent':[{'role':'assistant','text':'之前你不太喜欢白色POLO，这次有什么场合需要吗？'}]},['仅上班通勤需要白色POLO，平常还是不喜欢','是通勤要求才穿白色POLO，平时的偏好不要改','只因为上班要白色POLO，其他时候仍不喜欢','白色POLO仅通勤场合穿，之前不喜欢的记忆保留','这次白色POLO是上班需要，一般日常我还是不要白色'])
]
cases=[]
white_conflict={'state':{'conflicts':[{'key':'CATEGORY:POLO:COLOR:WHITE','scope':'POLO','dimension':'COLOR','value':'WHITE'}]},'recent':[{'role':'assistant','text':'白色POLO这次是特殊场合需要，还是你平时的喜好变了？'}]}
families += [
 ('single-top','SINGLE_TRY_ON',{}, {'retainedGarments':[top],'recent':[{'role':'assistant','text':'蓝色衬衫已选好，要看看这件穿在你身上的效果吗？'}]},['把刚选的这件穿到我身上','只换上衣，裤子保持原样','看看这件上衣上身的效果','就用刚才那件衬衫试穿吧','让我穿上刚选的蓝色衬衫，其他衣服别动']),
 ('single-bottom','SINGLE_TRY_ON',{}, {'retainedGarments':[bottom],'recent':[{'role':'assistant','text':'灰色直筒裤已选好，要只试穿这条裤子吗？'}]},['只换这条裤子，上衣保留','就刚才灰裤子，穿到我身上','给我看这条裤子的上身效果','这条裤子试一下，别换上衣','我想先只试穿选好的下装']),
 ('soft-memory','MEMORY_SOFT',{},white_conflict,['现在一般也愿意考虑白色POLO，不用完全排除','平时也可以看看白色POLO，只是以前不太喜欢','我的意思是白色POLO可以推荐，只是优先级低一点','白色POLO不必完全屏蔽，一般场合也能考虑','以后平常白色POLO也可以看，偏好放松一点']),
 ('changed-memory','MEMORY_CHANGED',{},white_conflict,['我改主意了，现在喜欢白色POLO，覆盖之前的偏好','以前不喜欢白色POLO，但现在喜欢了，改掉旧记忆','白色POLO现在喜欢，删除以前不喜欢的记录','我对白色POLO的喜好变了，现在喜欢，更新记忆','覆盖旧偏好吧，白色POLO我现在是喜欢的']),
 ('ambiguous-anchor','CLARIFY',{}, {'retainedGarments':[top,dict(top,candidateId='top-other',name='红色T恤')],'recent':[]},['用那件上衣帮我找裤子','两件上衣都有，拿那件配下装','帮我把其中一件上衣搭裤子','就那个上衣，给我找裤子吧','有两件上衣，帮那一件配裤子']),
 ('fabric-feedback','FEEDBACK',{}, {'candidates':[{'action':{'candidateId':'candidate-1'},'displayName':'挺括外套','attributes':[{'dimension':'FABRIC_APPEARANCE','value':'STRUCTURED','label':'挺括观感'}]}]},['这件的挺括观感不喜欢，换柔和一点','不喜欢这个外套看起来太挺括','这件面料看着太硬挺，我不要这种观感','候选一看起来太挺括了，不喜欢','这件的面料观感太挺括，我想换掉']),
 ('light-feedback','FEEDBACK',{}, {'candidates':[{'action':{'candidateId':'candidate-1'},'displayName':'浅色POLO','attributes':[{'dimension':'COLOR_TONE','value':'LIGHT','label':'浅色'}]}]},['不喜欢这件浅色配色','这件太浅了，我不要浅色POLO','这个浅色POLO不喜欢，换一件','候选一颜色太浅了，不喜欢','这件浅色不好看，别推荐同类浅色']),
 ('minimal-top','SEARCH',{'category':'TOP','style':'MINIMAL'}, {},['想独立买简约风上衣','帮我找几件极简风上装','挑些简约上衣给我看看','我想看看干净简约风的上衣','这次只买上衣，风格要简约']),
 ('sport-top','SEARCH',{'category':'TOP','style':'SPORTY'}, {},['我想独立找运动风上衣','帮我挑运动风的上装','看看运动风上衣有什么','上衣想要运动风，独立找款','推荐几件运动风的上衣']),
 ('commute-skirt','SEARCH',{'category':'SKIRT','occasion':'COMMUTE'}, {},['上班通勤想买裙子','找几条通勤穿的裙子','我要挑上班穿的裙装','独立找款，想买通勤裙子','推荐一些裙子，主要通勤用']),
 ('unverifiable-comfort','SEARCH',{'category':'TOP'}, {},['上衣必须不扎人，先找找','我想买穿着不闷热的上衣','想找手感柔软的上衣','给我找耐洗不起球的上衣','我想买透气吸汗的上衣']),
 ('whole-tryon-delegation','OTHER',{}, {'retainedGarments':[top,bottom],'recent':[{'role':'assistant','text':'你确认的整套搭配图已经好了。'}]},['把确认的整套穿到我身上','用刚才的全身照试穿整套','上下两件一起换到我身上','看看这套搭配在我身上的效果','不是单换一件，把完整的搭配试穿'])
]
for family,action,fields,context,messages in families:
 for n,message in enumerate(messages):
  data={'message':message,'scenario':'','state':{},'recent':[],'candidates':[],'retainedGarments':[]}|context
  expected={'action':action,'fields':fields}
  if action=='COMPANION_SEARCH':expected['anchorCandidateId']=context['retainedGarments'][0]['candidateId']
  if action=='FEEDBACK':expected['candidateId']='candidate-1';expected['reason']={'color-feedback':'COLOR','fabric-feedback':'FABRIC_APPEARANCE:STRUCTURED','light-feedback':'COLOR_TONE:LIGHT'}.get(family,'FIT_CLOSER')
  if family in ('unverifiable-material','unverifiable-comfort'):expected['unverifiable']=True
  if action=='APPROVE':expected['proposalIndex']=0
  if action.startswith('MEMORY_'):expected['conflictKey']='CATEGORY:POLO:COLOR:WHITE'
  cases.append({'id':f'{family}-{n+1}','family':family,'source':'ENGINEERED_CONTRACT','humanGold':False,'data':data,'expected':expected})
out=ROOT/'src/test/resources/fashion-guide-semantic-cases.json';out.parent.mkdir(parents=True,exist_ok=True)
out.write_text(json.dumps(cases,ensure_ascii=False,indent=2),encoding='utf-8')
print(f'Frozen semantic contracts: {len(cases)} cases, {len(families)} families')
