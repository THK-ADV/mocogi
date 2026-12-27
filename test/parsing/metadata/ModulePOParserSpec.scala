package parsing.metadata

import java.util.UUID

import helper.FakePOs
import helper.FakeSpecializations
import models.ModulePOMandatoryProtocol
import models.ModulePOOptionalProtocol
import org.scalatest.wordspec.AnyWordSpec
import org.scalatest.EitherValues
import org.scalatest.OptionValues
import parsing.metadata.ModulePOParser._
import parsing.types.ModulePOMandatory
import parsing.types.ParsedPOOptional
import parsing.ParserSpecHelper

class ModulePOParserSpec
    extends AnyWordSpec
    with ParserSpecHelper
    with EitherValues
    with OptionValues
    with FakePOs
    with FakeSpecializations {

  "A PO Parser" should {
    "parse a study program with no specialization" in {
      val input         = "- study_program: study_program.wi1"
      val (res1, rest1) = studyProgramParser.parse(input)
      assert(rest1.isEmpty)
      assert(res1.value._1.id == "wi1")
      assert(res1.value._2.isEmpty)
    }

    "resolve the complete PO id regardless of the order of overlapping ids" in {
      val wi10 = wi1.copy(id = "wi10", version = 10)
      for (pos <- List(Seq(wi1, wi10), Seq(wi10, wi1))) {
        val parser         = studyProgramParser(using pos, fakeSpecializations)
        val (result, rest) = parser.parse("- study_program: study_program.wi10\nnext")
        assert(result.value == (wi10, None))
        assert(rest == "next")
      }
    }

    "reject unknown ids that extend a known PO or specialization" in {
      for (id <- List("wi12", "wi1x", "wi1.wi1_vix", "wi1.")) {
        val input          = s"- study_program: study_program.$id"
        val (result, rest) = studyProgramParser.parse(input)
        assert(result.isLeft, id)
        assert(rest == input)
      }
    }

    "parse a study program with no specialization raw" in {
      val input         = "- study_program: study_program.wi1"
      val (res1, rest1) = studyProgramParserRaw.parse(input)
      assert(rest1.isEmpty)
      assert(res1.value._1 == "wi1")
      assert(res1.value._2.isEmpty)
    }

    "parse a study program with specialization" in {
      val input         = "- study_program: study_program.wi1.wi1_vi"
      val (res1, rest1) = studyProgramParser.parse(input)
      assert(rest1.isEmpty)
      assert(res1.value._1.id == "wi1")
      assert(res1.value._2.value.id == "wi1_vi")
    }

    "parse a study program with specialization raw" in {
      val input         = "- study_program: study_program.wi1.wi1_vi"
      val (res1, rest1) = studyProgramParserRaw.parse(input)
      assert(rest1.isEmpty)
      assert(res1.value._1 == "wi1")
      assert(res1.value._2.value == "wi1_vi")
    }

    "reject an unknown specialization" in {
      val input         = "- study_program: study_program.wi1.wi1_abc"
      val (res1, rest1) = studyProgramParser.parse(input)
      assert(rest1 == input)
      assert(
        res1.left.value.expected == "wi1_vi or mi1_az or itm1_ab or inf1_sc"
      )
      assert(res1.left.value.found == "wi1_abc")
    }

    "parse a single mandatory po with no specialization" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1
          |    recommended_semester:
          |      - 3
          |      - 4
          |    recommended_semester_part_time: 1""".stripMargin
      val (res, rest) = mandatoryParser.parse(input)
      assert(
        res.value == List(
          ModulePOMandatory(wi1, None, List(3, 4), Some(1))
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po with no specialization raw" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1
          |    recommended_semester:
          |      - 3
          |      - 4
          |    recommended_semester_part_time: 1""".stripMargin
      val (res, rest) = mandatoryParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOMandatoryProtocol("wi1", None, List(3, 4), Some(1))
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po with specialization" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1.wi1_vi
          |    recommended_semester:
          |      - 3
          |      - 4
          |    recommended_semester_part_time: 2""".stripMargin
      val (res, rest) = mandatoryParser.parse(input)
      assert(
        res.value == List(
          ModulePOMandatory(wi1, Some(vi), List(3, 4), Some(2))
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po with specialization raw" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1.wi1_vi
          |    recommended_semester:
          |      - 3
          |      - 4
          |    recommended_semester_part_time: 2""".stripMargin
      val (res, rest) = mandatoryParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOMandatoryProtocol("wi1", Some("wi1_vi"), List(3, 4), Some(2))
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po where recommended semester is missing" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1""".stripMargin
      val (res, rest) = mandatoryParser.parse(input)
      assert(
        res.value == List(ModulePOMandatory(wi1, None, Nil, None))
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po where recommended semester is missing raw" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1""".stripMargin
      val (res, rest) = mandatoryParserRaw.parse(input)
      assert(
        res.value == List(ModulePOMandatoryProtocol("wi1", None, Nil, None))
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po where recommended semester part time is missing" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1
          |    recommended_semester:
          |      - 3
          |      - 4""".stripMargin
      val (res, rest) = mandatoryParser.parse(input)
      assert(
        res.value == List(ModulePOMandatory(wi1, None, List(3, 4), None))
      )
      assert(rest.isEmpty)
    }

    "parse a single mandatory po where recommended semester part time is missing raw" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1
          |    recommended_semester:
          |      - 3
          |      - 4""".stripMargin
      val (res, rest) = mandatoryParserRaw.parse(input)
      assert(
        res.value == List(ModulePOMandatoryProtocol("wi1", None, List(3, 4), None))
      )
      assert(rest.isEmpty)
    }

    "parse many mandatory pos" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1
          |    recommended_semester:
          |      - 3
          |      - 4
          |    recommended_semester_part_time: 1
          |  - study_program: study_program.mi1
          |    recommended_semester: 5""".stripMargin
      val (res, rest) = mandatoryParser.parse(input)
      assert(
        res.value == List(
          ModulePOMandatory(wi1, None, List(3, 4), Some(1)),
          ModulePOMandatory(mi1, None, List(5), None)
        )
      )
      assert(rest.isEmpty)
    }

    "parse many mandatory pos raw" in {
      val input =
        """po_mandatory:
          |  - study_program: study_program.wi1
          |    recommended_semester:
          |      - 3
          |      - 4
          |    recommended_semester_part_time: 1
          |  - study_program: study_program.mi1
          |    recommended_semester: 5""".stripMargin
      val (res, rest) = mandatoryParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOMandatoryProtocol("wi1", None, List(3, 4), Some(1)),
          ModulePOMandatoryProtocol("mi1", None, List(5), None)
        )
      )
      assert(rest.isEmpty)
    }

    "dont parse a single po if there is none" in {
      val (res, rest) = parser.parse("foo: bar")
      assert(res.value.mandatory.isEmpty)
      assert(res.value.optional.isEmpty)
      assert(rest == "foo: bar")
    }

    "parse a single optional po with no specialization" in {
      val m1    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1
           |    instance_of: module.$m1
           |    part_of_catalog: false
           |    recommended_semester: 3""".stripMargin
      val (res, rest) = electiveParser.parse(input)
      assert(
        res.value == List(
          ParsedPOOptional(wi1, None, m1, partOfCatalog = false, List(3))
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single optional po with no specialization raw" in {
      val m1    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1
           |    instance_of: module.$m1
           |    part_of_catalog: false
           |    recommended_semester: 3""".stripMargin
      val (res, rest) = electiveParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOOptionalProtocol(
            "wi1",
            None,
            m1,
            partOfCatalog = false,
            List(3)
          )
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single optional po with specialization" in {
      val m1    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1.wi1_vi
           |    instance_of: module.$m1
           |    part_of_catalog: false
           |    recommended_semester: 3""".stripMargin
      val (res, rest) = electiveParser.parse(input)
      assert(
        res.value == List(
          ParsedPOOptional(wi1, Some(vi), m1, partOfCatalog = false, List(3))
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single optional po with specialization raw" in {
      val m1    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1.wi1_vi
           |    instance_of: module.$m1
           |    part_of_catalog: false
           |    recommended_semester: 3""".stripMargin
      val (res, rest) = electiveParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOOptionalProtocol(
            "wi1",
            Some("wi1_vi"),
            m1,
            partOfCatalog = false,
            List(3)
          )
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single optional po where recommended semester is missing" in {
      val m1    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1
           |    instance_of: module.$m1
           |    part_of_catalog: false""".stripMargin
      val (res, rest) = electiveParser.parse(input)
      assert(
        res.value == List(
          ParsedPOOptional(wi1, None, m1, partOfCatalog = false, Nil)
        )
      )
      assert(rest.isEmpty)
    }

    "parse a single optional po where recommended semester is missing raw" in {
      val m1    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1
           |    instance_of: module.$m1
           |    part_of_catalog: false""".stripMargin
      val (res, rest) = electiveParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOOptionalProtocol("wi1", None, m1, partOfCatalog = false, Nil)
        )
      )
      assert(rest.isEmpty)
    }

    "parse many optional pos" in {
      val m1    = UUID.randomUUID
      val m2    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1
           |    instance_of: module.$m1
           |    part_of_catalog: false
           |    recommended_semester: 3
           |  - study_program: study_program.inf1
           |    instance_of: module.$m2
           |    part_of_catalog: true
           |    recommended_semester:
           |      - 3
           |      - 1""".stripMargin
      val (res, rest) = electiveParser.parse(input)
      assert(
        res.value == List(
          ParsedPOOptional(wi1, None, m1, partOfCatalog = false, List(3)),
          ParsedPOOptional(inf1, None, m2, partOfCatalog = true, List(3, 1))
        )
      )
      assert(rest.isEmpty)
    }

    "parse many optional pos raw" in {
      val m1    = UUID.randomUUID
      val m2    = UUID.randomUUID
      val input =
        s"""po_optional:
           |  - study_program: study_program.wi1
           |    instance_of: module.$m1
           |    part_of_catalog: false
           |    recommended_semester: 3
           |  - study_program: study_program.inf1
           |    instance_of: module.$m2
           |    part_of_catalog: true
           |    recommended_semester:
           |      - 3
           |      - 1""".stripMargin
      val (res, rest) = electiveParserRaw.parse(input)
      assert(
        res.value == List(
          ModulePOOptionalProtocol(
            "wi1",
            None,
            m1,
            partOfCatalog = false,
            List(3)
          ),
          ModulePOOptionalProtocol(
            "inf1",
            None,
            m2,
            partOfCatalog = true,
            List(3, 1)
          )
        )
      )
      assert(rest.isEmpty)
    }
  }
}
