PREFIX skos: <http://www.w3.org/2004/02/skos/core#>

DELETE {
    << ?t ?y ?z >> ?ap ?av .
} WHERE {
    GRAPH ?g {
        ?t a skos:Concept ;
           skos:inScheme ?vocabulary .
        << ?t ?y ?z >> ?ap ?av .
    }
}
