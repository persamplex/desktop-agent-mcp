"""Bounded counterfactual planning over observed skills; no new action invention."""
import heapq, math
MAX_EXPANSIONS=4096
MAX_STEPS=8
MAX_ENQUEUED=8192
def simulate(rows,src,dst,limit=3):
    # Uniform-cost search (A* with admissible h=0). State includes the visited
    # marker set so different simple paths are not incorrectly pruned.
    graph={}
    for e in rows:graph.setdefault(e["source"],[]).append(e)
    for es in graph.values():es.sort(key=lambda e:e["skill_id"])
    queue=[(0.0,0,0,src,[],frozenset([src]),0.,1.)]
    serial=0;expanded=0;routes=[];seen_recipes=set();budget_hit=False
    while queue and expanded<MAX_EXPANSIONS and len(routes)<limit:
        cost,n,_,node,path,visited,ms,confidence=heapq.heappop(queue);expanded+=1
        if node==dst and path:
            # Distinct executable sequences, not duplicate graph decompositions.
            import json
            sig=json.dumps([s for e in path for s in e["steps"]],sort_keys=True,ensure_ascii=False)
            if sig not in seen_recipes:
                seen_recipes.add(sig)
                routes.append({"route":path,"estimated_ms":round(ms,1),"heuristic_confidence":round(confidence,3),
                    "risk_adjusted_cost":round(cost,1),"step_count":n,
                    "requires_validation":any(e.get("demonstration_only",False) for e in path)})
            continue
        for edge in graph.get(node,[]):
            target=edge["target"];steps=n+len(edge["steps"])
            if steps>MAX_STEPS or target in visited:continue
            if edge.get("parameters") and (path or target!=dst):continue
            r=max(.01,min(.999,float(edge["reliability"])))
            duration=max(1,float(edge["mean_ms"]))
            # Additive risk cost, equivalent to penalizing the product of
            # edge confidence estimates. It is not a calibrated probability.
            c=duration+700*(-math.log(r))+(500 if edge.get("demonstration_only") else 0)
            if serial>=MAX_ENQUEUED:
                budget_hit=True;break
            serial+=1
            heapq.heappush(queue,(cost+c,steps,serial,target,path+[edge],visited|{target},ms+duration,confidence*r))
    return {"alternatives":routes,"expanded_states":expanded,"search_limited":bool(budget_hit or (queue and expanded>=MAX_EXPANSIONS)),
            "confidence_is_heuristic":True,"historical_only":True}
