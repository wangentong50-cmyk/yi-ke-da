"""Isolated HTTP acceptance of rejected-item browsing and companion anchor restore."""
import importlib.util,json,pathlib
ROOT=pathlib.Path(__file__).resolve().parents[1]
spec=importlib.util.spec_from_file_location('h',ROOT/'scripts/test-storefront-feedback.py')
h=importlib.util.module_from_spec(spec);spec.loader.exec_module(h)
c=h.Client();results={}
try:
 c.start()
 initial=c.message('TOPS')
 selected=c.wait(c.call('/actions/select',{'action':h.attachments(initial)[0]['selectionAction']}))
 assert any(a['id']=='FIND_COMPANION' for a in selected['actions'])
 companions=c.workflow('FIND_COMPANION')
 rejected=h.attachments(companions)[0]['selectionAction']
 changed=c.feedback('DISLIKE',rejected)
 assert rejected['candidateId'] not in h.codes(changed)
 following=c.workflow('MORE_OPTIONS')
 assert h.attachments(following) and rejected['candidateId'] not in h.codes(following)
 previous=c.workflow('PREVIOUS_BATCH')
 assert h.attachments(previous) and rejected['candidateId'] not in h.codes(previous)
 results['rejected_item_not_restored_by_more_or_previous']=True
 board=c.wait(c.call('/actions/select',{'action':h.attachments(previous)[0]['selectionAction']}))
 assert h.attachments(board) and any(a['id']=='TRY_ON' for a in board['actions'])
 results['restored_companion_selection_keeps_anchor_and_automatically_composes']=True
 print('REJECTED_BROWSING_ALL_PASS',flush=True)
finally:
 (ROOT/'target/single-tryon-rejected-browsing-report.json').write_text(json.dumps(results,indent=2),encoding='utf-8')
 c.close()
