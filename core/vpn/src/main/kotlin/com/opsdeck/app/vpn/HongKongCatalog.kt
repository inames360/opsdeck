package com.opsdeck.app.vpn

/** The Hong Kong apps and sites OpsDeck knows. The package names were checked against Google Play. */
internal object HongKongCatalog {
    /** Hong Kong publishers: whoever owns a .hk domain names the app "hk.…". */
    val APP_PREFIXES: List<String> = listOf("hk.", "hko.", "com.hkbn.", "com.hkej.", "com.hkt.", "com.hktv.")

    val APPS: List<String> = listOf(
        // Banks, wallets and cards
        "com.hangseng.rbmobile", "com.hangseng.invex", "com.hangseng.cmbmobileapp", "com.bochk.app.aos", "com.bochk.bocpay",
        "com.bochk.igtb", "com.bochk.mortgage.android.hk", "com.bocconnect.prd", "com.mtel.androidbea", "com.bea.lrs",
        "ttl.android.winvest.ima.bea", "com.scb.breezebanking.hk", "com.dbs.hk.iwealthhk", "com.compass.rewards",
        "com.citibank.mobile.hk", "com.bankcomm.hkmb", "com.bankcomm.hkentp.z", "com.bankcomm.hk.stappn",
        "com.ccb.InternationalMobileBanking", "com.fubonhk.mobilebanking", "com.fubonhk.corpmobilebanking",
        "com.outSystems.FubonHKeKYC.prd", "com.winghang", "com.publicbank.p2p", "ttl.android.winvest.pub", "com.zhongan.ibank",
        "com.mox.app", "com.livibank.hk", "welab.bank", "com.airstarbank.mobilebanking", "com.alipay.antbank.hk.portal",
        "com.fusionbank.vb", "com.paobank.mobilebank.personal", "com.hsbcprivatebank.hsbcprivatebankinghk",
        "com.octopuscards.nfc_reader", "com.octopuscards.oepay.mportal", "com.hktpayment.tapngo",
        "com.americanexpress.android.acctsvcs.hk", "com.primecredit.local", "com.primecredit.projectPCL", "com.primecredit.dh",
        "zero.finance.instantcash", "com.westernunion.moneytransferr3app.hk", "com.transunion.hkmobile", "me.lulucard.app",
        "com.oslmobile", "com.icbc.icbcasia", "com.citic.inmotion", "com.MobileTreeApp",
        "hk.alipay.wallet", "com.hsbc.payme",
        // Stocks
        "com.brightsmart.android.etnet", "com.megahub.brightsmart.mtrader.activity", "com.app.chief", "com.ftl.hktrader",
        "com.usmart.stock", "cn.futu.trader", "com.zhuorui.securities", "eddid.international", "com.cathaysec.mobilex", "com.tsci.ecg",
        "com.tsci.cis", "com.tsci.css", "com.cmschina.cmschina_hk_app", "com.firstsechk.tc.trade", "com.fuqiang.sec.hk",
        "vip.winbull.invest.app", "com.aastocks.dzh", "com.aastocks.tradinggame", "com.etnet.android.iq", "com.etnet.android.tq",
        "com.gravitas.etnet", "com.etnet.calendar", "com.money.on", "com.pccw.finance", "com.hkex.soma",
        "com.huasheng.stock.gg",
        // Insurance and MPF
        "com.aiahk.idirect", "com.axa.hk.emma", "com.axa.hk.huma", "com.prudential.prumobile", "com.manulife.mpf",
        "com.manulife.move", "com.sunlife.hk.mysunlife", "com.sun_life_hong_kong.group_insurance", "com.taiping.hk.customer",
        "com.cpic.hkappandroid", "com.blua.app", "chubblifehk.clientmobileapp_apk", "com.eservice.apps.android",
        "org.mpfa.fundPlatform", "com.mpfier.app",
        // Government
        "hko.MyObservatory_v1_0", "com.hketransport", "hktd.flowbirdapp.com", "com.hkpost.android", "com.sosapp.user",
        "scameter.hk.cyberdefender", "com.hk.fsd", "com.igpsd.govnews_2_1", "com.hksarg.lcsd.hkplmobileapp",
        "com.lcsd.urbtix.maoyan", "gis.android.map", "gov.csb.govvacancies", "erecruit.police.gov.hk", "com.labour.wsa",
        "com.consumercouncil.autofuelcalculator", "com.hkdse",
        // Transport and travel
        "com.mtr.mtrmobile", "com.kmb.app1933", "com.nwfb", "com.btsl.route_search_app", "com.btsl.citybustourist",
        "com.hktramways.client", "app.hkbus", "app.buseta.hk", "app.hkTransport", "com.loohp.hkbuseta",
        "com.turtlefung.hknextbusarrival", "com.turtlefung.minibusarrival", "com.turtlefung.lrtarrival", "com.eks.minibus",
        "com.foong.hkbus", "com.goldenapps.taxi", "com.flytaxi.hktaxi", "com.dashapp.user", "com.madmadgroup.godtaxi",
        "com.cstaxi.taxifleet", "com.excaliburplus.protaxi", "com.xs2theworld.cxmobile", "com.am", "com.hkexpress.android",
        "com.hkairlines.b2c.app", "com.hongkongairport.app.myflight", "com.hongkongairport.taxi", "com.wilsonparking",
        "com.hkwww.carpart", "com.wingontravel.m", "com.egltours.memberloyalty", "com.disney.hongkongdisneyland_goo",
        "com.clp.charger", "echarge.main", "ev.chargeforfuture.hk", "com.exxonmobil.esso.hk",
        "com.shell.sitibv.noncnmainlandshell", "uni.UNI42811E9",
        // Shopping, delivery and food
        "com.hktv.android.hktvmall", "com.hktv.android.hktvmalllite", "com.hktv.android.hktvmerchantevoucher",
        "com.parknshop.parknshopapp", "com.asw.moneyback", "com.ndn.android.watsons", "com.asw.health", "com.rtahk.wellcome",
        "com.rtasia.intl", "com.mannings", "com.rtahk.seveneleven", "com.yuurewards.app", "com.pccw.clublike",
        "com.ztore.neigbuy", "fortress.fortressapp", "com.suning.mobile.hkebuy", "com.yohohongkong", "networld.price.app",
        "com.citysuper.crm", "com.bonjourhk.m", "pricerite.hk", "com.muji.app.dev", "com.otl", "com.openrice.android",
        "com.cdc.cdcmember", "com.fairwood.app", "com.kfchk.app.and2021", "com.pizzahut.app", "com.starbucks.hk",
        "com.gogoalsoft.pacificcoffee", "com.eatizen.android", "com.maxims.genkiapp", "com.tamjai.android", "com.tamjaisamgor.hk",
        "com.yoshinoyahk.android", "com.sthonore", "com.chagee.application.zh", "com.weecreation.shop.greentea",
        // Malls
        "com.shkp.shkmalls", "com.mis.sinorewards", "com.linkreit.shopper.prd", "com.k11.membership",
        "com.timessquare", "com.pacificplace.app", "com.taikooplus.app", "com.taikooplace.tpapp", "com.langhamplace.app",
        "com.kaishing.liveEasy", "com.ktsp.app",
        // TV, radio, news and forums
        "com.tvb.mytvsuper", "com.tvb.mytvsuper.atv", "com.tvb.mytvsuper.atv.launcher", "com.tvb.iNews", "com.hktve.viutv",
        "com.viu.phone", "com.viu.pad", "com.viu.tv", "com.pccw.nowplayer", "com.pccw.nowotttv", "euro.pccw.view",
        "com.now.newsapp", "tv.htv.app", "tv.htv.androidtv", "com.utv", "com.hk.rthk", "rthk.news", "cn.hktool.android.action",
        "com.cr881903.archive", "com.now.moov", "com.hk01.news_app", "com.news.on", "singtao.android.hkheadline",
        "com.singtao.iread.headline", "com.mingpao.mpnewsandroid", "com.mingpao.epaper", "com.mingpao.jump",
        "com.mingpao.monthly", "com.hket.news", "com.hkej", "com.hkej.express", "com.hkej.reader", "com.hkej.universalreader",
        "com.hkej.ereader", "com.hkej.edu", "am730.legato.com.am730", "com.scmp.newspulse", "com.yahoo.infohub", "com.lihkg.app",
        "com.oelasolutions.hkgolden1", "networld.discuss2.app", "bk.androidreader", "com.hyread.reader.hk", "com.suep.hkpl",
        "com.hkwww.www", "com.thirtysparks.sunny",
        // Tickets and cinemas
        "com.cityline", "com.hkticketing.hkting", "com.hkshowtime.showtime", "gt.farm.hkmovies", "gd.com.client.broadway",
        "com.mtel.mclcinema", "com.emperor.cinemas", "com.gdeasia.cgv", "com.bestar.cinemas",
        // Phone, internet and energy
        "com.pccw.myhkt", "com.one2free.cs", "com.IOIO.cs", "com.pccw.mobile.sip02", "com.hkt.clubsim.postpaid",
        "com.hktstarhomecall.android.app", "com.smartone.smartonecare", "com.smartone.smartoneprepaid", "com.smartone.home5gbb",
        "com.smartone.mysimaccount", "com.smartone.valuegb", "com.hthk.SUPREME", "com.ChinaMobile", "com.chinamobile.callmanager", "com.cmhk.smarthome",
        "com.niust.hongkong", "com.hkbn.myaccount", "com.hkbn.smarthome", "com.hkbn.infinitehome", "com.hkbn.voiceapp",
        "net.hkbn.ih", "net.hkbn.wificonhomesecurity", "com.hgc.myhgc", "com.cherrypicks.clp", "com.hkelectric.cma",
        "com.TownGas", "com.towngas.towngasfun",
        // Homes and jobs
        "com.hse28.hse28_2", "com.evaland.app", "com.centanet.centaline", "com.centaline.cis", "com.midland.mrinfo",
        "com.hkp.hkpInfo", "spacious.home", "com.hket.android.ctjobs", "com.recruit.android", "com.recruit.jobs.part.time",
        "com.hellotoby.consumer.android", "com.hellotoby.servicepro.android", "com.hktdc.hktdcmobile", "com.hktdc.appgazine",
        "com.hkcec.gohkcec",
        // Health
        "com.hkt.nightingale", "com.hkshgp.android.patientapp", "org.unionhospital.uh", "com.inc.drnow", "com.thmc.telemedicine",
        "com.turtlefung.hkaewaiting", "com.pure.international.pure360",
        // Schools
        "com.broadlearning.eclass", "com.broadlearning.eclassstudent", "com.broadlearning.eclassteacher",
        "com.broadlearning.dkiparent", "com.pccw.hktedu.parentapp", "net.hkedcity.apps.edcityteacher", "com.cardapp.hkust.cic",
        "com.ombiel.campusm.hkul", "edu.eduhk.emobileapp", "com.polyulife", "com.polyu.hostel", "com.hkstp.parksapp",
        "com.wayfind",
        // Racing. The betting app comes from the site of the Jockey Club, not from Google Play.
        "com.hkjc.member", "com.hkjc.bet",
        // Used in several places, but with a Hong Kong service
        "com.sankuai.sailor.afooddelivery", "com.global.foodpanda.android", "com.thecarousell.Carousell", "com.jobsdb",
        "com.offerToday", "com.klook", "com.kkday.member", "com.pinkoi", "com.sf.hmto", "com.mcdonalds.mobileapp",
        "global.longbridge.app.android", "com.syfe", "com.eatigo", "com.ichiran.android", "ctrip.english",
        "com.lalamove.hkg", "com.lalamove.driver.hkg", "com.gogox.consumer", "com.gogox.driver"
    )

    /** Hong Kong sites that neither end in .hk nor always answer from a Hong Kong address. */
    val SITES: List<String> = listOf(
        "28hse.com", "881903.com", "aastocks.com", "airstarbank.com", "alipayhk.com", "asiamiles.com", "baby-kingdom.com",
        "bastillepost.com", "bochk.com", "bonjourhk.com", "broadwaylifestyle.com", "cathay.com", "cathaypacific.com",
        "chbank.com", "chiyubank.com", "cityline.com", "cmbwinglungbank.com", "cncbinternational.com", "d100.net",
        "dahsing.com", "dotdotnews.com", "earnmorecard.com", "egltours.com", "emperorcapital.com", "emperorcinemas.com",
        "fusionbank.com", "futuhk.com", "gogox.com", "hangseng.com", "hellotoby.com", "hgcbroadband.com", "hk.jobsdb.com",
        "hk.yahoo.com", "hk01.com", "hkbea-cyberbanking.com", "hkbea.com", "hkbn.net", "hkbnes.net", "hkbus.app", "hkcec.com",
        "hkcsl.com", "hkedcity.net", "hkej.com", "hkelectric.com", "hket.com", "hketaxi.com", "hkexpress.com", "hkgolden.com",
        "hkjc.com", "hkmovie6.com", "hkpc.org", "hksh.com", "hkstp.org", "hksuning.com", "hkt.com", "hktdc.com",
        "hkticketing.com", "hktramways.com", "hktvmall.com", "hongkongairlines.com", "hongkongairport.com",
        "hongkongdisneyland.com", "hongkongfp.com", "house730.com", "hoy.tv", "i-cable.com", "inmediahk.net", "k11.com",
        "kfchk.com", "lih.kg", "lihkg.com", "linkhk.com", "linkreit.com", "livibank.com", "marketplacebyjasons.com",
        "mclcinema.com", "mingpao.com", "moovup.com", "mox.com", "mytvsuper.com", "neigbuy.com", "netvigator.com", "now.com",
        "nowe.com", "on.cc", "onthelist.com", "openrice.com", "osl.com", "pacificcoffee.com", "pccw.com", "pingandb.com",
        "primecredit.com", "ricacorp.com", "sasa.com", "scmp.com", "smartone.com", "stheadline.com", "sthonore.com",
        "sundaykiss.com", "taihing.com", "taikooplace.com", "tjsamgor.com", "towngas.com", "towngasfun.com", "townhealth.com",
        "tvb.com", "union.org", "utvhk.com", "uwants.com", "viu.com", "viu.tv", "weekendhk.com", "welab.bank", "wenweipo.com",
        "wewacard.com", "wilsonparking.com", "wingontravel.com", "yohohongkong.com", "za.group",
        "hk.centanet.com", "oir.centanet.com", "elebank.com", "klub-11.com", "hkbnes.com", "hk.chinamobile.com",
        "hk.bankcomm.com", "hk.cntaiping.com", "lalamove.com"
    )
}
